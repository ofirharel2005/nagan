-- Player controls drawn to match the TV player: the title and the line under it at the bottom left, a thin seek bar
-- with the buttons under it, the volume at the bottom right, and four buttons at the top right.
-- Everything is laid out for a 1912 x 1070 screen and scaled to the real window.
-- The built-in mpv controls are turned off (--osc=no); this file draws its own and works with the mouse.
local utils = require "mp.utils"

local HIDE_AFTER = 2.5 -- seconds the controls stay after the mouse last moved (they stay while paused)
local PW, PH = 256, 144 -- size of the picture of a second
local CACHE_MAX = 2000  -- pictures kept on disk for one film
local SWEEP_STEP = 5    -- a picture every 5 seconds is made in the background, so the bar fills up quickly
local REF_W, REF_H = 1912, 1070

local overlay = mp.create_osd_overlay("ass-events")
local visible, shownAt, lastMouse = false, 0, nil
local menuOpen = false  -- the list of subtitles and audio tracks is open
local menuScroll = 0    -- first row of that list that is shown
local subLang = nil     -- the language picked in the subtitles panel (nil: none)
local boxes = {}        -- clickable places from the last drawing
local pictures = {}     -- second -> raw picture data, or "loading"
local pictureCount = 0
local shownPicture = nil
local sweepPos = 0

-- the playlist of this player (the episodes of a series), for the episodes panel
local episodes = {}
-- the bundled mpv runs for the pictures: its path comes from the player's request file
local exe = "mpv"
local logoDue = false   -- a drawn name is on its way: for the first seconds the name in letters is not shown
local enhance = false   -- the AI picture: on or off, kept for the next time
local night = { on = false, till = 0, check = 60, touched = 0, asked = nil } -- the night mode; check: minutes, 0 never asks
local level, anime = 1, false -- 1: the biggest model, 2: a small one, 3: only sharpening. Anime has models of its own
do
    local f = io.open("items.json", "rb")
    if f then
        local req = utils.parse_json(f:read("*a") or "") or {}
        f:close()
        if req.exe then exe = req.exe end
        episodes = req.items or {}
        episodes.live = req.live == true
        level = tonumber(req.enhance) or 0
        enhance = level > 0
        logoDue = req.logo == true
        if level < 1 or level > 3 then level = 1 end
        anime = req.anime == true
        if type(req.night) == "table" then
            night.till, night.check = tonumber(req.night.till) or 0, tonumber(req.night.check) or 60
            night.on = night.till > os.time()
        end
    end
end

local function now() return mp.get_time() end

local function fmt(t)
    t = math.max(0, math.floor(t or 0))
    local h, m, s = math.floor(t / 3600), math.floor(t % 3600 / 60), t % 60
    if h > 0 then return string.format("%d:%02d:%02d", h, m, s) end
    return string.format("%02d:%02d", m, s)
end

local function ii(v) return math.floor(v + 0.5) end
-- ASS colours are written blue-green-red: "F5B301" becomes "01B3F5"
local function bgr(h) return h:sub(5, 6) .. h:sub(3, 4) .. h:sub(1, 2) end
local GOLD = bgr("F5B301")  -- the gold of the TV player
local WHITE = "FFFFFF"

-- ASS drawing helpers (coordinates in pixels of the screen)
local function poly(p)
    local t = { string.format("m %.2f %.2f", p[1], p[2]) }
    for i = 3, #p, 2 do t[#t + 1] = string.format("l %.2f %.2f", p[i], p[i + 1]) end
    return table.concat(t, " ") .. " "
end
local function rect(x, y, w, h) return poly({ x, y, x + w, y, x + w, y + h, x, y + h }) end
local function circle(cx, cy, r, reverse)
    local p, n = {}, 28
    for i = 0, n - 1 do
        local a = (reverse and -1 or 1) * 2 * math.pi * i / n
        p[#p + 1] = cx + r * math.cos(a); p[#p + 1] = cy + r * math.sin(a)
    end
    return poly(p)
end
-- a ring: a circle with a hole in it, the hole running the other way
local function ring(cx, cy, r, t) return circle(cx, cy, r) .. circle(cx, cy, r - t, true) end
-- a piece of a ring from angle a1 to a2 (radians)
local function arcRing(cx, cy, r, t, a1, a2)
    local p, n = {}, 24
    for i = 0, n do local a = a1 + (a2 - a1) * i / n; p[#p + 1] = cx + r * math.cos(a); p[#p + 1] = cy + r * math.sin(a) end
    for i = n, 0, -1 do local a = a1 + (a2 - a1) * i / n; p[#p + 1] = cx + (r - t) * math.cos(a); p[#p + 1] = cy + (r - t) * math.sin(a) end
    return poly(p)
end
local function rectRing(x, y, w, h, t)
    return rect(x, y, w, h) .. poly({ x + t, y + t, x + t, y + h - t, x + w - t, y + h - t, x + w - t, y + t })
end
local function line(x1, y1, x2, y2, t)
    local dx, dy = x2 - x1, y2 - y1
    local L = math.sqrt(dx * dx + dy * dy)
    local nx, ny = -dy / L * t / 2, dx / L * t / 2
    return poly({ x1 + nx, y1 + ny, x2 + nx, y2 + ny, x2 - nx, y2 - ny, x1 - nx, y1 - ny })
end

-- the icons, drawn around a centre (cx, cy) in a square of size sz; the strokes are t thick
local function icon(kind, cx, cy, sz)
    local t = math.max(1.6, sz * 0.1)
    if kind == "play" then
        return poly({ cx - sz * 0.3, cy - sz * 0.45, cx - sz * 0.3, cy + sz * 0.45, cx + sz * 0.42, cy })
    elseif kind == "pause" then
        return rect(cx - sz * 0.3, cy - sz * 0.42, sz * 0.2, sz * 0.84) .. rect(cx + sz * 0.1, cy - sz * 0.42, sz * 0.2, sz * 0.84)
    elseif kind == "pip" then
        return rectRing(cx - sz * 0.5, cy - sz * 0.4, sz, sz * 0.8, t) .. rect(cx - sz * 0.05, cy + sz * 0.02, sz * 0.4, sz * 0.26)
    elseif kind == "speed" then
        return arcRing(cx, cy + sz * 0.12, sz * 0.5, t, math.pi, 2 * math.pi) .. line(cx, cy + sz * 0.12, cx + sz * 0.26, cy - sz * 0.2, t) .. circle(cx, cy + sz * 0.12, sz * 0.07)
    elseif kind == "cc" then
        return arcRing(cx - sz * 0.22, cy, sz * 0.36, t, math.pi * 0.35, math.pi * 1.65) .. arcRing(cx + sz * 0.22, cy, sz * 0.36, t, math.pi * 0.35, math.pi * 1.65)
    elseif kind == "audio" then
        return rect(cx - sz * 0.5, cy - sz * 0.14, sz * 0.2, sz * 0.28)
            .. poly({ cx - sz * 0.3, cy - sz * 0.14, cx - sz * 0.02, cy - sz * 0.42, cx - sz * 0.02, cy + sz * 0.42, cx - sz * 0.3, cy + sz * 0.14 })
            .. arcRing(cx + sz * 0.12, cy, sz * 0.3, t, -math.pi / 3, math.pi / 3)
    elseif kind == "enhance" or kind == "enhance-off" then
        -- off: a smaller star drawn the other way round leaves only the outline
        local function points(x, y, r, from, to, step)
            local p = {}
            for i = from, to, step do
                local a, q = math.pi / 4 * i - math.pi / 2, i % 2 == 0 and r or r * 0.36
                p[#p + 1] = x + q * math.cos(a); p[#p + 1] = y + q * math.sin(a)
            end
            return poly(p)
        end
        local function star(x, y, r)
            local out = points(x, y, r, 0, 7, 1)
            if kind == "enhance-off" then out = out .. points(x, y, r - sz * 0.12, 7, 0, -1) end
            return out
        end
        return star(cx - sz * 0.1, cy + sz * 0.08, sz * 0.46) .. star(cx + sz * 0.36, cy - sz * 0.32, sz * 0.22)
    elseif kind == "night" or kind == "night-off" then
        -- a crescent: the big circle's edge from tip to tip, and back along a smaller one
        local function moon(k)
            local p, R, q = {}, sz * 0.5 * k, sz * 0.4 * k
            local ox, oy = cx - sz * 0.02, cy + sz * 0.02
            local a0, a1 = math.rad(8), math.rad(262)
            for i = 0, 24 do local a = a0 + (a1 - a0) * i / 24; p[#p + 1] = ox + R * math.cos(a); p[#p + 1] = oy + R * math.sin(a) end
            local x0, y0, x9, y9 = p[1], p[2], p[#p - 1], p[#p]
            for i = 1, 11 do -- the hollow side
                local t = i / 12
                local bx, by = ox - q * 0.12, oy + q * 0.12
                p[#p + 1] = (1 - t) ^ 2 * x9 + 2 * t * (1 - t) * bx + t ^ 2 * x0
                p[#p + 1] = (1 - t) ^ 2 * y9 + 2 * t * (1 - t) * by + t ^ 2 * y0
            end
            return p
        end
        local p = moon(1)
        if kind == "night" then return poly(p) end
        local out = ""
        for i = 1, #p, 2 do
            local j = i + 2 > #p and 1 or i + 2
            out = out .. line(p[i], p[i + 1], p[j], p[j + 1], t * 0.8)
        end
        return out
    elseif kind == "next" then
        return poly({ cx - sz * 0.42, cy - sz * 0.42, cx - sz * 0.42, cy + sz * 0.42, cx + sz * 0.22, cy }) .. rect(cx + sz * 0.28, cy - sz * 0.42, sz * 0.14, sz * 0.84)
    elseif kind == "copy" then
        return rectRing(cx - sz * 0.2, cy - sz * 0.42, sz * 0.62, sz * 0.62, t) .. rectRing(cx - sz * 0.42, cy - sz * 0.2, sz * 0.62, sz * 0.62, t)
    elseif kind == "info" then
        return ring(cx, cy, sz * 0.5, t) .. circle(cx, cy - sz * 0.2, sz * 0.07) .. rect(cx - sz * 0.07, cy - sz * 0.06, sz * 0.14, sz * 0.4)
    elseif kind == "group" then
        return circle(cx - sz * 0.2, cy - sz * 0.22, sz * 0.16) .. circle(cx + sz * 0.2, cy - sz * 0.22, sz * 0.16)
            .. rect(cx - sz * 0.42, cy + sz * 0.02, sz * 0.84, sz * 0.36)
    elseif kind == "compress" then
        local out = ""
        for _, d in ipairs({ { -1, -1 }, { 1, -1 }, { -1, 1 }, { 1, 1 } }) do
            local ex, ey = cx + d[1] * sz * 0.2, cy + d[2] * sz * 0.2
            out = out .. line(ex + d[1] * sz * 0.3, ey, ex, ey, t) .. line(ex, ey + d[2] * sz * 0.3, ex, ey, t)
        end
        return out
    elseif kind == "close" then
        return line(cx - sz * 0.4, cy - sz * 0.4, cx + sz * 0.4, cy + sz * 0.4, t) .. line(cx + sz * 0.4, cy - sz * 0.4, cx - sz * 0.4, cy + sz * 0.4, t)
    elseif kind == "vol" then
        return rect(cx - sz * 0.5, cy - sz * 0.14, sz * 0.2, sz * 0.28)
            .. poly({ cx - sz * 0.3, cy - sz * 0.14, cx - sz * 0.02, cy - sz * 0.42, cx - sz * 0.02, cy + sz * 0.42, cx - sz * 0.3, cy + sz * 0.14 })
            .. arcRing(cx + sz * 0.12, cy, sz * 0.3, t, -math.pi / 3, math.pi / 3)
            .. arcRing(cx + sz * 0.12, cy, sz * 0.5, t, -math.pi / 3, math.pi / 3)
    end
    return ""
end

local function drawing(path, color, alpha)
    return string.format("{\\an7\\pos(0,0)\\bord0\\shad0\\1c&H%s&\\1a&H%s&\\p1}%s{\\p0}", color, alpha, path)
end

-- text: anchor 4 is middle left, 6 middle right, 2 bottom centre
local function text(str, x, y, size, anchor, bold)
    return string.format("{\\an%d\\pos(%d,%d)\\fs%d\\b%d\\bord1\\shad1\\1c&H%s&\\3c&H000000&\\4c&H000000&}%s",
        anchor, ii(x), ii(y), ii(size), bold and 1 or 0, WHITE, str)
end
local function colored(str, x, y, size, anchor, color)
    return string.format("{\\an%d\\pos(%d,%d)\\fs%d\\b0\\bord0\\shad0\\1c&H%s&}%s", anchor, ii(x), ii(y), ii(size), color, str)
end

-- the pictures are made by the bundled mpv from the same address, in this folder.
-- One picture is made at a time, so the film and the pictures stay within the two streams a subscription allows.
-- The second the mouse is on goes first; the rest are made along the film in the background.
local PICTURES = false -- off: the seek bar shows only the time under the mouse
local MAX_JOBS = 1 -- the subscription allows two streams at once: the film and one picture
local jobs = 0
local hoverQueue = {}
local fileGen = 0
local pump

local function startJob(sec)
    local path = mp.get_property("path")
    if not path or path == "" then return false end
    jobs = jobs + 1
    pictures[sec] = "loading"
    local gen = fileGen
    local tmp = "tmp-" .. sec .. ".raw"
    local args = { exe, "--no-config", "--no-audio", "--no-osc", "--ytdl=no", "--hr-seek=no", "--start=" .. tostring(sec),
        "--frames=1", "--vf=scale=" .. PW .. ":" .. PH .. ",format=bgra", "--o=" .. tmp, "--of=rawvideo", "--ovc=rawvideo", path }
    mp.command_native_async({ name = "subprocess", args = args, playback_only = false }, function()
        local f = io.open(tmp, "rb")
        local data = f and f:read("*a")
        if f then f:close() end
        os.remove(tmp)
        if gen == fileGen then
            pictures[sec] = nil
            if data and #data == PW * PH * 4 then
                local name = "pv-" .. sec .. ".raw"
                local o = io.open(name, "wb")
                if o then o:write(data); o:close(); pictures[sec] = name end
            end
        end
        jobs = jobs - 1
        pump()
    end)
    return true
end

-- the next second of the film that has no picture yet, in the background
local function nextSweep()
    local dur = mp.get_property_number("duration") or 0
    if dur <= 0 then return nil end
    while sweepPos < dur and pictures[sweepPos] ~= nil do sweepPos = sweepPos + SWEEP_STEP end
    if sweepPos >= dur then return nil end
    local sec = sweepPos
    sweepPos = sweepPos + SWEEP_STEP
    return sec
end

-- starts pictures while there are free places: the mouse's requests first
pump = function()
    if not PICTURES then return end
    while jobs < MAX_JOBS do
        local sec = table.remove(hoverQueue, 1)
        if not sec then
            sec = nextSweep()
            if not sec then return end
        end
        if pictures[sec] == nil and not startJob(sec) then return end
    end
end

-- asks for the picture of the second the mouse is on
local function makePicture(sec)
    if not PICTURES then return end
    if pictures[sec] ~= nil then return end
    for i = #hoverQueue, 1, -1 do if hoverQueue[i] == sec then table.remove(hoverQueue, i) end end
    table.insert(hoverQueue, 1, sec)
    while #hoverQueue > 4 do table.remove(hoverQueue) end
    pump()
end

-- the picture of the second, or of the nearest second that has one already
local function nearestFile(sec)
    if pictures[sec] and pictures[sec] ~= "loading" then return pictures[sec] end
    for d = 1, 600 do
        local a, b = pictures[sec - d], pictures[sec + d]
        if a and a ~= "loading" then return a end
        if b and b ~= "loading" then return b end
    end
    return nil
end

-- the picture is drawn by mpv itself, on overlay number 7
local function clearPicture()
    if shownPicture then mp.commandv("overlay-remove", "7") end
    shownPicture = nil
end

local function alphaOf(opacity) return string.format("%02X", ii(255 * (1 - opacity))) end

-- the pictures of the episodes: TMDB's stills, made into small raw pictures by a copy of mpv in the background
local THUMB_W, THUMB_H = 200, 113
local THUMB_ID = 40     -- overlay numbers 41 and up are the pictures of the panel (7 is the seek preview)
local thumbFile = {}    -- picture address -> raw file, "loading" or "none"
local thumbQueue = {}   -- addresses waiting for a copy of mpv
local thumbJobs = 0
local thumbCount = 0
local thumbIds = {}     -- overlays shown now
local thumbsShown = ""  -- what they show, so they are drawn again only when it changes
local redraw = function() end

local function thumbAddress(u) return (u:gsub("/original/", "/w300/")) end

local function pumpThumbs()
    while thumbJobs < 2 and #thumbQueue > 0 do
        local addr = table.remove(thumbQueue, 1)
        thumbJobs = thumbJobs + 1
        thumbCount = thumbCount + 1
        local tmp = "th-" .. thumbCount .. ".raw"
        local args = { exe, "--no-config", "--no-audio", "--no-osc", "--ytdl=no", "--frames=1",
            "--vf=lavfi=[scale=" .. THUMB_W .. ":" .. THUMB_H .. ":force_original_aspect_ratio=increase,crop=" .. THUMB_W .. ":" .. THUMB_H .. ",format=bgra]",
            "--o=" .. tmp, "--of=rawvideo", "--ovc=rawvideo", addr }
        mp.command_native_async({ name = "subprocess", args = args, playback_only = false }, function()
            local f = io.open(tmp, "rb")
            local data = f and f:read("*a") or ""
            if f then f:close() end
            if #data == THUMB_W * THUMB_H * 4 then
                thumbFile[addr] = tmp
            else
                thumbFile[addr] = "none"
                os.remove(tmp)
            end
            thumbJobs = thumbJobs - 1
            pumpThumbs()
            if menuOpen == "episodes" then redraw() end
        end)
    end
end

local function requestThumb(addr)
    if thumbFile[addr] ~= nil then return end
    thumbFile[addr] = "loading"
    table.insert(thumbQueue, addr)
    pumpThumbs()
end

-- puts the pictures on the screen at their places (only when they change)
local function syncThumbs(spec)
    local parts = {}
    for _, t in ipairs(spec) do parts[#parts + 1] = t.id .. ":" .. t.x .. ":" .. t.y .. ":" .. t.file end
    local sig = table.concat(parts, "|")
    if sig == thumbsShown then return end
    thumbsShown = sig
    for _, id in ipairs(thumbIds) do mp.commandv("overlay-remove", tostring(id)) end
    thumbIds = {}
    for _, t in ipairs(spec) do
        mp.commandv("overlay-add", tostring(t.id), string.format("%d", t.x), string.format("%d", t.y), t.file,
            "0", "bgra", tostring(THUMB_W), tostring(THUMB_H), tostring(THUMB_W * 4))
        thumbIds[#thumbIds + 1] = t.id
    end
end

-- the drawn name of the title (core.js makes it), on overlay number 8, in place of the name in letters
local logo, logoTry, logoFrom, logoShown = nil, 0, 0, ""
local function findLogo()
    if logo or now() < logoTry then return end
    if logoFrom == 0 then logoFrom = now() end
    logoTry = now() + 0.2
    local f = io.open("logo.json", "rb")
    if not f then return end
    local got = utils.parse_json(f:read("*a") or "")
    f:close()
    if type(got) == "table" and tonumber(got.w) and tonumber(got.h) then logo = got end
end
local function showLogo(x, bottom, maxW, maxH)
    if not logo then return false end
    local k = math.min(maxW / logo.w, maxH / logo.h)
    local w, h = math.floor(logo.w * k), math.floor(logo.h * k)
    local at = string.format("%d:%d:%d:%d", x, bottom - h, w, h)
    if at ~= logoShown then
        logoShown = at
        local args = { "overlay-add", "8", string.format("%d", x), string.format("%d", bottom - h), "logo.bgra", "0", "bgra",
            string.format("%d", logo.w), string.format("%d", logo.h), string.format("%d", logo.w * 4) }
        args[11], args[12] = string.format("%d", w), string.format("%d", h)
        if not mp.commandv(unpack(args)) then -- a player that cannot resize a picture
            args[11], args[12] = nil, nil
            args[4] = string.format("%d", bottom - logo.h)
            mp.commandv(unpack(args))
        end
    end
    return true
end
local function hideLogo()
    if logoShown ~= "" then mp.commandv("overlay-remove", "8"); logoShown = "" end
end

-- the episodes of the list being played, in a panel on the right: a picture and the episode, the one that plays is in gold,
-- and a click on another plays it. The panel's background leaves a gap for each picture, so the picture is not dimmed.
-- the number of characters in a text (UTF-8 continuation bytes do not count)
local function charCount(str) return #str - select(2, str:gsub("[\128-\191]", "")) end

-- cuts a text into lines of about maxChars characters, at spaces; at most maxLines, and the last one ends with "…" when cut
local function wrapText(str, maxChars, maxLines)
    local lines, cur = {}, ""
    for word in str:gmatch("%S+") do
        local try = cur == "" and word or (cur .. " " .. word)
        if charCount(try) > maxChars and cur ~= "" then
            lines[#lines + 1] = cur
            cur = word
        else
            cur = try
        end
    end
    if cur ~= "" then lines[#lines + 1] = cur end
    if #lines > maxLines then
        local last = lines[maxLines]
        while charCount(last) > maxChars - 1 do last = last:gsub("[%z\1-\127\194-\244][\128-\191]*$", "") end
        for i = #lines, maxLines + 1, -1 do lines[i] = nil end
        lines[maxLines] = last .. "…"
    end
    return lines
end

-- the episodes of the list being played, in a panel on the right: a picture, the episode, its name and a short description.
-- The one that plays is in gold, and a click on another plays it. The panel's background leaves a gap for each picture,
-- so the picture is not dimmed.
local function episodesPanel(W, H, out)
    boxes = {}
    local pw = math.floor(W * 0.46)
    local px1, px2 = W - pw, W
    local pad = math.floor(H * 0.03)
    local BG, BGA = "141210", "12"
    local hy = math.floor(H * 0.07)
    local top = hy + math.floor(H * 0.05)
    out[#out + 1] = drawing(rect(px1, 0, pw, top), BG, BGA)
    out[#out + 1] = colored("פרקים", px2 - pad, hy, math.floor(H * 0.034), 6, WHITE)
    -- the close button, on the other side of the title
    local bw, bh = math.floor(pw * 0.26), math.floor(H * 0.045)
    local bx, by = px1 + pad, hy - bh / 2
    out[#out + 1] = drawing(rect(bx, by, bw, bh), "2A2622", "20")
    out[#out + 1] = colored("סגור", bx + bw / 2, hy, math.floor(H * 0.022), 5, WHITE)
    boxes[#boxes + 1] = { x1 = bx, y1 = by, x2 = bx + bw, y2 = by + bh, action = function() menuOpen = false; redraw() end }

    local rowH = THUMB_H + 16
    local sizes = { label = math.floor(H * 0.026), name = math.floor(H * 0.024), plot = math.floor(H * 0.021) }
    local SOFT = "C8C8C8"
    local maxRows = math.max(1, math.floor((H - top) / rowH))
    if menuScroll > #episodes - maxRows then menuScroll = #episodes - maxRows end
    if menuScroll < 0 then menuScroll = 0 end
    local playing = mp.get_property_number("playlist-pos", 0) or 0
    local thumbX = px1 + pad
    local spec = {}
    local drawn = 0
    for row = 1, maxRows do
        local idx = menuScroll + row
        local e = episodes[idx]
        if not e then break end
        drawn = row
        local y0 = top + rowH * (row - 1)
        local ty = y0 + math.floor((rowH - THUMB_H) / 2)
        local gx2 = thumbX + THUMB_W
        local addr = (e.thumb and e.thumb ~= "") and thumbAddress(e.thumb) or nil
        local ready = false
        if addr then
            requestThumb(addr)
            local f = thumbFile[addr]
            if f ~= "loading" and f ~= "none" and f ~= nil then
                ready = true
                spec[#spec + 1] = { id = THUMB_ID + row, x = thumbX, y = ty, file = f }
            end
        end
        -- the background: around the picture when there is one, otherwise all of the row
        if ready then
            if thumbX > px1 then out[#out + 1] = drawing(rect(px1, y0, thumbX - px1, rowH), BG, BGA) end
            out[#out + 1] = drawing(rect(gx2, y0, px2 - gx2, rowH), BG, BGA)
            if ty > y0 then out[#out + 1] = drawing(rect(thumbX, y0, THUMB_W, ty - y0), BG, BGA) end
            if ty + THUMB_H < y0 + rowH then out[#out + 1] = drawing(rect(thumbX, ty + THUMB_H, THUMB_W, y0 + rowH - ty - THUMB_H), BG, BGA) end
        else
            out[#out + 1] = drawing(rect(px1, y0, pw, rowH), BG, BGA)
        end
        local isNow = idx - 1 == playing
        if isNow then
            out[#out + 1] = drawing(rect(gx2 + math.floor(pad / 2), y0 + math.floor(rowH * 0.1), px2 - gx2 - pad, math.floor(rowH * 0.8)), GOLD, "66")
            if ready then -- a gold frame round the picture of the episode that plays
                local t = 3
                out[#out + 1] = drawing(rect(thumbX - t, ty - t, THUMB_W + 2 * t, t), GOLD, "00")
                out[#out + 1] = drawing(rect(thumbX - t, ty + THUMB_H, THUMB_W + 2 * t, t), GOLD, "00")
                out[#out + 1] = drawing(rect(thumbX - t, ty, t, THUMB_H), GOLD, "00")
                out[#out + 1] = drawing(rect(gx2, ty, t, THUMB_H), GOLD, "00")
            end
        end
        -- the text, beside the picture: the episode, its name, then its description (cut to two lines)
        local textRight = px2 - pad
        local textW = textRight - ((ready and gx2 or px1) + pad)
        local function fit(size) return math.max(10, math.floor(textW / (size * 0.52))) end
        local lines = {}
        -- the top line is the season and episode alone; the name comes below it
        local label = (e.season and e.episode and e.season > 0 and e.episode > 0)
            and ("S" .. e.season .. " E" .. e.episode) or ((e.line2 and e.line2 ~= "") and e.line2 or (e.title or ""))
        lines[#lines + 1] = { text = label, size = sizes.label, color = WHITE }
        if e.ename and e.ename ~= "" then
            lines[#lines + 1] = { text = wrapText(e.ename, fit(sizes.name), 1)[1], size = sizes.name, color = WHITE }
        end
        if e.eplot and e.eplot ~= "" then
            for _, l in ipairs(wrapText(e.eplot, fit(sizes.plot), 2)) do
                lines[#lines + 1] = { text = l, size = sizes.plot, color = SOFT }
            end
        end
        local total = 0
        for _, l in ipairs(lines) do total = total + math.floor(l.size * 1.3) end
        local cy = y0 + math.floor((rowH - total) / 2)
        for _, l in ipairs(lines) do
            local lh = math.floor(l.size * 1.3)
            out[#out + 1] = colored(l.text, textRight, cy + math.floor(lh / 2), l.size, 6, l.color)
            cy = cy + lh
        end
        local target = idx - 1
        boxes[#boxes + 1] = { x1 = px1, y1 = y0, x2 = px2, y2 = y0 + rowH, action = function() mp.commandv("playlist-play-index", tostring(target)); menuOpen = false; redraw() end }
    end
    local endY = top + rowH * drawn
    if endY < H then out[#out + 1] = drawing(rect(px1, endY, pw, H - endY), BG, BGA) end
    syncThumbs(spec)
end

-- a rounded rectangle, for the chosen row and the buttons of the panels
local function roundRect(x, y, w, h, r)
    local p = {}
    local function corner(cx, cy, a1)
        for i = 0, 6 do
            local a = a1 + (math.pi / 2) * i / 6
            p[#p + 1] = cx + r * math.cos(a); p[#p + 1] = cy + r * math.sin(a)
        end
    end
    corner(x + w - r, y + r, -math.pi / 2)
    corner(x + w - r, y + h - r, 0)
    corner(x + r, y + h - r, math.pi / 2)
    corner(x + r, y + r, math.pi)
    return poly(p)
end

-- text with its own colour and weight (the colour in the usual hex, not reversed)
local function styled(str, x, y, size, anchor, color, bold)
    return string.format("{\\an%d\\pos(%d,%d)\\fs%d\\b%d\\bord0\\shad0\\1c&H%s&}%s",
        anchor, ii(x), ii(y), ii(size), bold and 1 or 0, color, str)
end

local function trackLabel(t)
    local ch = (t["demux-channels"] or ""):gsub("%(.-%)", "")
    if ch:match("^unknown") then ch = "" end
    local codec = t.codec and string.upper(t.codec) or ""
    local parts = {}
    if t.lang and t.lang ~= "" then parts[#parts + 1] = t.lang else parts[#parts + 1] = "track " .. tostring(t.id) end
    local extra = {}
    if ch ~= "" then extra[#extra + 1] = ch end
    if codec ~= "" then extra[#extra + 1] = codec end
    if #extra > 0 then parts[#parts + 1] = "(" .. table.concat(extra, ", ") .. ")" end
    return table.concat(parts, " ")
end

-- the speed, audio and subtitles panels: a dark panel at the side, the chosen item in gold with a tick.
-- The speed panel is on the left, the others on the right. Picking an item closes the panel; the delay buttons do not.
local function sidePanel(kind, W, H, out)
    boxes = {}
    local pad = math.floor(H * 0.035)
    local pw = math.floor(W * (kind == "subs" and 0.56 or 0.36))
    local px1 = kind == "speed" and 0 or (W - pw)
    local px2 = px1 + pw
    out[#out + 1] = drawing(rect(px1, 0, pw, H), "0C0C0C", "38")

    local tsize = math.floor(H * 0.052)
    local ty = pad + math.floor(tsize * 0.6)
    local titles = { speed = "Playback speed", audio = "Audio Tracks", subs = "Subtitles", night = "מצב לילה" }
    out[#out + 1] = styled(titles[kind], px1 + pad, ty, tsize, 4, WHITE, false)
    local top = ty + math.floor(tsize * 0.8) + pad
    local rowH = math.floor(H * 0.066)
    local fs = math.floor(H * 0.03)
    local small = math.floor(H * 0.023)
    local radius = math.floor(rowH * 0.22)

    -- one row of a list; a row that is on is gold with a black tick
    local function listRow(x1, x2, yy, label, sub, on, action, keep)
        if on then
            out[#out + 1] = drawing(roundRect(x1, yy + 4, x2 - x1, rowH - 8, radius), GOLD, "00")
            local cy, cx = yy + rowH * 0.5, x2 - pad * 0.9
            local t = math.max(2, math.floor(fs * 0.22))
            out[#out + 1] = drawing(line(cx - fs * 0.5, cy, cx - fs * 0.1, cy + fs * 0.4, t) .. line(cx - fs * 0.1, cy + fs * 0.4, cx + fs * 0.5, cy - fs * 0.4, t), "000000", "00")
            out[#out + 1] = styled(label, x1 + pad * 0.8, sub and (yy + rowH * 0.4) or (yy + rowH * 0.5), fs, 4, "000000", true)
            if sub then out[#out + 1] = styled(sub, x1 + pad * 0.8, yy + rowH * 0.74, small, 4, "1A1A1A", false) end
        else
            out[#out + 1] = styled(label, x1 + pad * 0.8, sub and (yy + rowH * 0.4) or (yy + rowH * 0.5), fs, 4, WHITE, false)
            if sub then out[#out + 1] = styled(sub, x1 + pad * 0.8, yy + rowH * 0.74, small, 4, "A9A9A9", false) end
        end
        if action then
            boxes[#boxes + 1] = { x1 = x1, y1 = yy, x2 = x2, y2 = yy + rowH, action = function()
                action()
                if not keep then menuOpen = false end
                redraw()
            end }
        end
    end

    if kind == "speed" then
        local cur = mp.get_property_number("speed", 1)
        for i, v in ipairs({ 0.25, 0.5, 0.75, 1, 1.25, 1.5, 1.75, 2 }) do
            listRow(px1 + pad, px2 - pad, top + rowH * (i - 1), string.format("%gx", v), nil,
                math.abs(cur - v) < 0.01, function() mp.set_property("speed", v) end)
        end

    elseif kind == "night" then
        listRow(px1 + pad, px2 - pad, top, "פועל", nil, night.on, function() night.set(true) end, true)
        listRow(px1 + pad, px2 - pad, top + rowH, "כבוי", nil, not night.on, function() night.set(false) end, true)
        if night.on then
            out[#out + 1] = styled("אם נרדמתי, לשאול אחרי:", px1 + pad, top + rowH * 2.6, small, 4, "A9A9A9", false)
            for i, m in ipairs({ 30, 60, 90, 0 }) do
                listRow(px1 + pad, px2 - pad, top + rowH * (2 + i), m == 0 and "לא לשאול" or (m .. " דקות בלי לגעת בכלום"), nil, night.check == m,
                    function() night.check = m; night.keep() end, true)
            end
        end

    elseif kind == "audio" then
        local tracks = mp.get_property_native("track-list") or {}
        local n = 0
        for _, t in ipairs(tracks) do
            if t.type == "audio" then
                n = n + 1
                local id = t.id
                listRow(px1 + pad, px2 - pad, top + rowH * 1.25 * (n - 1), trackLabel(t), t.title, t.selected,
                    function() mp.set_property("aid", id) end)
            end
        end
        -- the delay of the sound, in steps of 50 ms
        local y = top + rowH * 1.25 * n + pad
        out[#out + 1] = styled("Audio Delay", px1 + pad, y, small, 4, "A9A9A9", false)
        local by = y + pad * 0.8
        local bh = math.floor(rowH * 0.8)
        local function button(x1, w, label, action)
            out[#out + 1] = drawing(roundRect(x1, by, w, bh, radius), "FFFFFF", "E8")
            out[#out + 1] = styled(label, x1 + w / 2, by + bh / 2, fs, 5, "000000", false)
            boxes[#boxes + 1] = { x1 = x1, y1 = by, x2 = x1 + w, y2 = by + bh, action = function() action(); redraw() end }
        end
        local d = mp.get_property_number("audio-delay", 0) or 0
        local bw = math.floor(pw * 0.14)
        button(px1 + pad, bw, "-", function() mp.set_property_number("audio-delay", math.floor((d - 0.05) * 1000 + 0.5) / 1000) end)
        out[#out + 1] = styled(string.format("%+.3fs", d), px1 + pad + bw + pad * 0.8 + (pw * 0.14), by + bh / 2, fs, 5, WHITE, false)
        button(px1 + pad + bw + pad * 0.8 + pw * 0.28, bw, "+", function() mp.set_property_number("audio-delay", math.floor((d + 0.05) * 1000 + 0.5) / 1000) end)
        local rw = math.floor(pw * 0.26)
        button(px2 - pad - rw, rw, "Reset", function() mp.set_property_number("audio-delay", 0) end)

    else -- subtitles: the languages on the left, the subtitles of the chosen language on the right
        local tracks = mp.get_property_native("track-list") or {}
        local subs = {}
        for _, t in ipairs(tracks) do if t.type == "sub" then subs[#subs + 1] = t end end
        local colL = px1 + pad
        local colR = px1 + math.floor(pw * 0.42)
        local colLx2 = colR - pad
        out[#out + 1] = styled("Languages", colL, top, small, 4, "A9A9A9", false)
        out[#out + 1] = styled("Subtitles", colR, top, small, 4, "A9A9A9", false)
        local y0 = top + rowH * 0.6
        local langs, seen = {}, {}
        for _, t in ipairs(subs) do
            local key = t.lang or "und"
            if not seen[key] then seen[key] = true; langs[#langs + 1] = key end
        end
        listRow(colL, colLx2, y0, "None", nil, subLang == nil, function() mp.set_property("sid", "no") subLang = nil end, true)
        for i, key in ipairs(langs) do
            listRow(colL, colLx2, y0 + rowH * i, key, nil, subLang == key, function() subLang = key end, true)
        end
        if subLang == nil then
            out[#out + 1] = styled("None", colR + pad * 0.8, y0 + rowH * 0.5, fs, 4, "9A9A9A", false)
        else
            local n = 0
            for _, t in ipairs(subs) do
                if (t.lang or "und") == subLang then
                    n = n + 1
                    local id = t.id
                    listRow(colR, px2 - pad, y0 + rowH * (n - 1), t.title ~= nil and t.title ~= "" and t.title or ("track " .. tostring(t.id)), nil, t.selected,
                        function() mp.set_property("sid", id) end)
                end
            end
        end
    end
end

-- the better picture: a small neural network (ai.glsl) redraws every frame at twice the size on the graphics card.
-- Then clear.glsl sharpens it, at any size. When the computer cannot keep up, a lighter model is used, and at last it goes off.
-- For a few seconds after the button is pressed only the right half is changed, with a line between, so the difference shows.
local halfUntil, shaderFault = nil, false
local function useShaders(half)
    if half then
        local f = io.open("clear.glsl", "rb")
        local code = f and f:read("*a") or ""
        if f then f:close() end
        local n
        code, n = code:gsub("vec4 hook%(%) {", [[vec4 hook() {
    float side = HOOKED_pos.x - 0.5;
    if (abs(side) * HOOKED_size.x < 1.5) return vec4(0.96, 0.70, 0.0, 1.0);
    if (side < 0.0) return HOOKED_tex(HOOKED_pos);]], 1)
        local out = n == 1 and io.open("half.glsl", "wb")
        if out then
            out:write(code); out:close()
            mp.set_property_native("glsl-shaders", { "half.glsl" })
            halfUntil = now() + 6
            return
        end
    end
    halfUntil = nil
    local model = ({ anime and "anime-big.glsl" or "ai-big.glsl", anime and "anime.glsl" or "ai.glsl" })[level]
    mp.set_property_native("glsl-shaders", model and { model, "clear.glsl" } or { "clear.glsl" })
end
mp.enable_messages("warn")
mp.register_event("log-message", function(e)
    if enhance and not shaderFault and e.prefix:find("^vo/gpu") and e.text:lower():find("shader") then
        shaderFault = true
        mp.osd_message("כרטיס המסך לא הצליח להפעיל חלק משיפור התמונה", 5)
    end
end)
local enhanceFrom, enhanceDrops = nil, 0
local function setEnhance(on, keep)
    enhance = on
    if on then useShaders(keep) else mp.set_property("glsl-shaders", ""); halfUntil = nil end
    enhanceFrom = nil
    if keep then
        local f = io.open("enhance", "wb")
        if f then f:write(on and tostring(level) or "0"); f:close() end
    end
end
local function toggleEnhance()
    if not enhance and mp.get_property("current-vo") ~= "gpu-next" then
        mp.osd_message("שיפור התמונה לא נתמך במחשב הזה", 3)
        return
    end
    level = 1
    setEnhance(not enhance, true)
    if not enhance then mp.osd_message("שיפור תמונה: כבוי", 2)
    else mp.osd_message("שיפור תמונה פועל. לכמה שניות: שמאל רגיל, ימין משופר", 6) end
    redraw()
end
local function watchEnhance()
    if not enhance then return end
    if halfUntil and now() > halfUntil then useShaders(false) end
    if mp.get_property_bool("pause") or mp.get_property_bool("paused-for-cache") or mp.get_property_bool("seeking") or mp.get_property_bool("core-idle") then
        enhanceFrom = nil
        return
    end
    local drops = mp.get_property_number("frame-drop-count") or 0
    if not enhanceFrom then enhanceFrom, enhanceDrops = now() + 3, nil; return end -- the first seconds do not count
    if now() < enhanceFrom then return end
    if not enhanceDrops or drops < enhanceDrops then enhanceDrops = drops; return end
    if drops - enhanceDrops > 12 then
        if level < 3 then -- a lighter model first
            level = level + 1
            useShaders(false)
            enhanceFrom = nil
            local f = io.open("enhance", "wb")
            if f then f:write(tostring(level)); f:close() end
            return
        end
        setEnhance(false, true)
        mp.osd_message("שיפור התמונה כבה: המחשב לא מספיק מהיר בשבילו", 4)
    elseif now() - enhanceFrom > 8 then enhanceFrom, enhanceDrops = now(), drops end
end

-- the times known for this episode (see drawSkip), and what the information button says about them
local intro, credits, introFile, timesFrom = nil, nil, nil, {}
local function timesText()
    local a = intro and ("פתיח: " .. fmt(intro.start) .. " עד " .. fmt(intro["end"]) .. " (" .. (timesFrom.intro or "") .. ")") or "פתיח: לא נמצא זמן"
    local b = credits and ("סוף התוכן: " .. fmt(credits.start) .. " (" .. (timesFrom.credits or "") .. ")") or "סוף התוכן: לא נמצא זמן"
    return (mp.get_property("media-title") or "") .. "\n" .. a .. "\n" .. b
end

local function draw()
    local W, H = mp.get_osd_size()
    if not W or W <= 0 or not H or H <= 0 then return end
    overlay.res_x, overlay.res_y = W, H
    boxes = {}
    clearPicture()
    local out = {}
    local s = H / REF_H
    local function L(x) return x * s end                 -- a place counted from the left edge
    local function R(x) return W - (REF_W - x) * s end   -- counted from the right edge
    local function T(y) return y * s end                 -- counted from the top
    local function B(y) return H - (REF_H - y) * s end   -- counted from the bottom

    -- darker bands at the top and at the bottom, so the controls read on a bright picture
    -- with the episodes panel open the bands stop at its edge, so they do not dim the pictures in it
    local bandW = menuOpen == "episodes" and (W - math.floor(W * 0.36)) or W
    local function band(y0, y1, o0, o1, steps)
        local h = (y1 - y0) / steps
        for i = 0, steps - 1 do
            local o = o0 + (o1 - o0) * (i + 0.5) / steps
            local a, b = ii(y0 + h * i), ii(y0 + h * (i + 1))
            out[#out + 1] = drawing(rect(0, a, bandW, b - a), "000000", alphaOf(o))
        end
    end
    band(H * 0.6, H, 0, 0.8, 24)
    band(0, H * 0.14, 0.55, 0, 12)

    -- the title and the line under it, bottom left
    local show = mp.get_property_native("user-data/hanagan/show") or ""
    local line2 = mp.get_property_native("user-data/hanagan/line2") or ""
    local title = show ~= "" and show or (mp.get_property("media-title") or "")
    findLogo()
    if not showLogo(math.floor(L(20)), math.floor(B(910)), 420 * s, 120 * s) and title ~= "" and not (logoDue and now() - logoFrom < 3) then
        out[#out + 1] = text(title, L(24), B(895), 30 * s, 4, true)
    end
    if line2 ~= "" then out[#out + 1] = text(line2, L(24), B(926), 19 * s, 4, false) end

    -- the seek bar: grey, the part buffered in light grey, and the played part in gold
    local dur = mp.get_property_number("duration") or 0
    local pos = mp.get_property_number("time-pos") or 0
    local cache = mp.get_property_number("demuxer-cache-time") or pos
    local frac = dur > 0 and math.min(1, pos / dur) or 0
    local bufFrac = dur > 0 and math.min(1, math.max(frac, cache / dur)) or 0
    local x1, x2 = L(22), W - 25 * s
    local th = math.max(3, ii(7 * s))
    local ty = B(973)
    out[#out + 1] = drawing(rect(x1, ty, x2 - x1, th), bgr("4F5150"), "00")
    out[#out + 1] = drawing(rect(x1, ty, (x2 - x1) * bufFrac, th), bgr("B8B9B7"), "00")
    out[#out + 1] = drawing(rect(x1, ty, (x2 - x1) * frac, th), GOLD, "00")
    local reach = math.floor(H * 0.025)
    boxes[#boxes + 1] = { x1 = x1, y1 = ty - reach, x2 = x2, y2 = ty + th + reach, seek = true, sx1 = x1, sx2 = x2 }

    -- the place under the mouse on the seek bar shows its time above the bar
    local p = mp.get_property_native("mouse-pos")
    if visible and dur > 0 and p and p.x >= x1 and p.x <= x2 and p.y >= ty - reach and p.y <= ty + th + reach then
        local t = (p.x - x1) / (x2 - x1) * dur
        out[#out + 1] = text(fmt(t), p.x, ty - 12 * s, 17 * s, 2, false)
    end

    -- the buttons under the bar: the play button, then the icons
    local cy = B(1020)
    local r = 24 * s
    local pcx = L(47)
    local paused = mp.get_property_bool("pause")
    -- white like the others; a button turns gold only under the mouse
    local mouse = mp.get_property_native("mouse-pos")
    local function tint(x, y, half)
        local on = mouse and mouse.hover ~= false and math.abs(mouse.x - x) <= half and math.abs(mouse.y - y) <= half
        return on and GOLD or WHITE
    end
    out[#out + 1] = drawing(icon(paused and "play" or "pause", pcx, cy, r * 1.0), tint(pcx, cy, r), "00")
    boxes[#boxes + 1] = { x1 = pcx - r, y1 = cy - r, x2 = pcx + r, y2 = cy + r, action = function() mp.commandv("cycle", "pause") end }

    local isz = 24 * s
    local function button(kind, xr, action)
        local cx = L(xr)
        out[#out + 1] = drawing(icon(kind, cx, cy, isz), tint(cx, cy, isz * 0.8), "00")
        boxes[#boxes + 1] = { x1 = cx - isz * 0.8, y1 = cy - isz * 0.8, x2 = cx + isz * 0.8, y2 = cy + isz * 0.8, action = action }
    end
    local function toast() mp.osd_message("לא זמין במחשב", 2) end
    -- one list at a time: a button opens its list, the same button again closes it
    local function toggleMenu(kind)
        if menuOpen == kind then menuOpen = false else menuOpen = kind end
        menuScroll = 0
        if menuOpen == "episodes" then menuScroll = math.max(0, (mp.get_property_number("playlist-pos", 0) or 0) - 2) end
        if menuOpen == "subs" then
            subLang = nil
            for _, t in ipairs(mp.get_property_native("track-list") or {}) do
                if t.type == "sub" and t.selected then subLang = t.lang or "und" end
            end
        end
        draw()
    end
    -- the next episode, only when there is one; the other buttons move aside for it
    local nx = 0
    if not episodes.live and (mp.get_property_number("playlist-pos") or 0) + 1 < #episodes then
        nx = 58
        button("next", 105, function() mp.commandv("playlist-next") end)
    end
    button("pip", 105 + nx, function() mp.commandv("cycle", "ontop") end)
    button("speed", 163 + nx, function() toggleMenu("speed") end)
    button("cc", 221 + nx, function() toggleMenu("subs") end)
    button("audio", 279 + nx, function() toggleMenu("audio") end)
    button(enhance and "enhance" or "enhance-off", 337 + nx, toggleEnhance)
    button(night.on and "night" or "night-off", 395 + nx, function() toggleMenu("night") end)
    button("copy", 453 + nx, function()
        if #episodes > 1 then toggleMenu("episodes") else mp.osd_message("אין פרקים נוספים בניגון הזה", 2) end
    end)
    button("info", 511 + nx, function() mp.osd_message(timesText(), 5) end)

    -- the time, and the volume with its knob, bottom right
    out[#out + 1] = text(fmt(pos) .. " / " .. fmt(dur), R(1887), cy, 19 * s, 6, false)
    local vcx = R(1580)
    out[#out + 1] = drawing(icon("vol", vcx, cy, isz), WHITE, "00")
    local vx1, vx2 = R(1606), R(1756)
    local vy = B(1020.5)
    local vth = math.max(3, ii(5 * s))
    local steps = 14
    for i = 0, steps - 1 do
        local f = (i + 0.5) / steps
        local c = string.format("%02X%02X%02X", ii(108 + (237 - 108) * f), ii(100 + (114 - 100) * f), ii(78 + (68 - 78) * f))
        out[#out + 1] = drawing(rect(vx1 + (vx2 - vx1) * i / steps, vy - vth / 2, (vx2 - vx1) / steps + 1, vth), bgr(c), "00")
    end
    local vol = math.min(1, math.max(0, (mp.get_property_number("volume") or 100) / 100))
    local kx = vx1 + (vx2 - vx1) * vol
    out[#out + 1] = drawing(rect(vx1, vy - vth / 2, kx - vx1, vth), GOLD, "00")
    out[#out + 1] = drawing(circle(kx, vy, 9 * s), WHITE, "00")
    boxes[#boxes + 1] = { x1 = vx1 - 8 * s, y1 = vy - 14 * s, x2 = vx2 + 8 * s, y2 = vy + 14 * s, volume = true, vx1 = vx1, vx2 = vx2 }

    -- the buttons at the top right: a group, the window on top, full screen, and close
    local ty0 = T(42)
    local tsz = 24 * s
    local function topButton(kind, xr, action)
        local cx = R(xr)
        out[#out + 1] = drawing(icon(kind, cx, ty0, tsz), tint(cx, ty0, tsz * 0.8), "00")
        boxes[#boxes + 1] = { x1 = cx - tsz * 0.8, y1 = ty0 - tsz * 0.8, x2 = cx + tsz * 0.8, y2 = ty0 + tsz * 0.8, action = action }
    end
    topButton("group", 1702, toast)
    topButton("pip", 1757, function() mp.commandv("cycle", "ontop") end)
    topButton("compress", 1810, function() mp.commandv("cycle", "fullscreen") end)
    topButton("close", 1864, function() mp.command("quit") end)

    -- the subtitle and audio tracks of the film: a compact panel above the audio button, the chosen track in gold
    if menuOpen == "episodes" then
        episodesPanel(W, H, out)
    elseif menuOpen then
        sidePanel(menuOpen, W, H, out)
    end

    if menuOpen ~= "episodes" then syncThumbs({}) end
    overlay.data = table.concat(out, "\n")
    overlay:update()
end
redraw = draw

-- The night mode: a levelled sound, warmer and darker colours, and a question when nobody touched anything for long.
-- With no answer the player closes, and hanagan.lua keeps the place where the viewer was last awake.
local NIGHT_LASTS, ASK_FOR = 10 * 3600, 60
local warm = mp.create_osd_overlay("ass-events")
warm.z = -10
local question = mp.create_osd_overlay("ass-events")
question.z = 20
local answerKeys = { "SPACE", "ENTER", "ESC", "BS", "LEFT", "RIGHT", "UP", "DOWN", "ANY_UNICODE", "MBTN_RIGHT" }
function night.keep()
    local f = io.open("night", "wb")
    if f then f:write(night.till .. " " .. night.check); f:close() end
end
function night.paint()
    mp.commandv("af", "remove", "@night")
    if night.on then
        if not mp.commandv("af", "add", "@night:lavfi=[acompressor=threshold=0.032:ratio=4:attack=6:release=350:knee=4:makeup=2.8,alimiter=limit=0.7:level=false]") then
            mp.osd_message("הצבעים והעצירה פועלים, אבל את הקול לא הצלחתי לאזן", 4)
        end
        warm.res_x, warm.res_y = 1000, 1000
        warm.data = drawing(rect(-10, -10, 1020, 1020), bgr("582400"), "C7")
        warm:update()
    else warm:remove() end
end
function night.set(on)
    night.on, night.till = on, on and os.time() + NIGHT_LASTS or 0
    night.keep()
    night.paint()
    night.awake()
end
function night.awake()
    night.touched = now()
    if night.asked then
        night.asked = nil
        question:remove()
        for _, k in ipairs(answerKeys) do mp.remove_key_binding("hanagan-here-" .. k) end
    end
    mp.commandv("script-message", "hanagan-awake")
end
function night.watch()
    if not night.on or night.check <= 0 then
        if night.asked then night.awake() end
        return
    end
    if not night.asked then
        if mp.get_property_bool("pause") or mp.get_property_bool("core-idle") then return end
        if now() - night.touched < night.check * 60 then return end
        night.asked = now()
        for _, k in ipairs(answerKeys) do mp.add_forced_key_binding(k, "hanagan-here-" .. k, night.awake) end
    end
    local left = ASK_FOR - (now() - night.asked)
    if left <= 0 then mp.commandv("script-message", "hanagan-slept"); night.on = false; return end
    local W, H = mp.get_osd_size()
    if not W or W <= 0 or not H or H <= 0 then return end
    local s = H / REF_H
    question.res_x, question.res_y = W, H
    question.data = drawing(roundRect(W / 2 - 330 * s, H / 2 - 95 * s, 660 * s, 190 * s, 22 * s), "181410", "18") .. "\n"
        .. styled("עדיין צופה?", W / 2, H / 2 - 32 * s, 46 * s, 5, WHITE, true) .. "\n"
        .. styled("הזז את העכבר או לחץ על מקש כדי להמשיך (" .. math.ceil(left) .. ")", W / 2, H / 2 + 34 * s, 27 * s, 5, "D0D0D0", false)
    question:update()
end
-- a place chosen on the bar, the sound or a pause also say that someone is here. What the player does by itself when a file opens does not
local opened = 0
mp.register_event("start-file", function() opened = now() end)
mp.register_event("seek", function() if now() - opened > 6 then night.awake() end end)
for _, p in ipairs({ "pause", "volume", "mute" }) do mp.observe_property(p, "native", function() if now() - opened > 6 then night.awake() end end) end
night.touched = now()
if night.on then mp.add_timeout(0.3, night.paint) end

-- One button with two uses. While the opening plays it jumps over it. When the closing credits begin it goes to the next
-- episode, and does so by itself after a few seconds; Esc keeps the credits. core.js finds the times. When the credits'
-- place is not known, or a scene comes after them, the button only waits for a click.
local NEXT_WAIT = 10   -- seconds from the credits' start to the next episode
local NEXT_LAST = 45  -- with no known credits: the button shows in the last seconds of the episode
local skipOverlay = mp.create_osd_overlay("ass-events")
skipOverlay.z = 10
local introTry, introAsk, introEnd, skipBox = 0, nil, 0, nil -- introAsk: the episode to ask for; introEnd: until when answers may come
local skipMode, nextLeft, nextSeen, nextStay = nil, nil, 0, false -- nextStay: Esc was pressed, the credits stay
local function skipIntro()
    if skipMode == "next" then
        mp.commandv("script-message", "hanagan-done")
        mp.commandv("playlist-next")
    elseif intro then mp.commandv("seek", tostring(intro["end"]), "absolute+exact") end
end
local function hideSkip()
    if not skipBox then return end
    skipBox, skipMode, nextLeft = nil, nil, nil
    skipOverlay:remove()
    mp.remove_key_binding("hanagan-skip")
    mp.remove_key_binding("hanagan-stay")
end
-- what the button is for at this place of the episode, and whether it may go on by itself
local function skipUse(pos)
    if intro and pos >= intro.start and pos < intro["end"] - 1 then return "intro" end
    local n, dur = mp.get_property_number("playlist-pos") or 0, mp.get_property_number("duration") or 0
    local ep = episodes[n + 1]
    if nextStay or dur <= 0 or not episodes[n + 2] or not ep or (tonumber(ep.episode) or 0) <= 0 then return nil end
    -- times that do not fit this copy of the episode are not used
    if credits and credits.start > dur * 0.5 and credits.start < dur - 3 then
        if pos < credits.start then return nil end
        local more = credits.scene or (credits["end"] > 0 and dur - credits["end"] > 40)
        return "next", not more
    end
    if dur > 300 and dur - pos < NEXT_LAST then return "next", false end
end
local function drawSkip()
    if introAsk then
        local d = mp.get_property_number("duration") or 0
        local f = d > 0 and io.open("want", "wb")
        if f then
            f:write(introAsk .. " " .. string.format("%.3f", d)); f:close()
            introFile, introAsk, introEnd = "intro-" .. introAsk .. ".json", nil, now() + 25
        end
    end
    if introFile and now() > introEnd then introFile = nil end
    if introFile and now() - introTry > 0.5 then
        introTry = now()
        local f = io.open(introFile, "rb")
        if f then
            local got = utils.parse_json(f:read("*a") or "")
            f:close()
            if type(got) == "table" then
                local a, c = got.intro, got.credits
                if a and tonumber(a.start) and tonumber(a["end"]) then intro = a end
                if c and tonumber(c.start) and tonumber(c["end"]) then credits = c end
                timesFrom = got.from or {}
            end
        end
    end
    local pos = mp.get_property_number("time-pos")
    local use, auto
    if pos and not menuOpen then use, auto = skipUse(pos) end
    if not use then hideSkip(); return end
    if use ~= skipMode then hideSkip() end
    local W, H = mp.get_osd_size()
    if not W or W <= 0 or not H or H <= 0 then return end
    if not skipBox then
        skipMode = use
        -- Enter goes on only when the episode itself is over
        if use == "intro" or credits then mp.add_forced_key_binding("ENTER", "hanagan-skip", skipIntro) end
        if use == "next" and auto then
            nextLeft, nextSeen = NEXT_WAIT, now()
            mp.add_forced_key_binding("ESC", "hanagan-stay", function() nextStay = true; hideSkip() end)
        end
    end
    local label = "דלג על הפתיח"
    if use == "next" then
        label = "לפרק הבא"
        if nextLeft then
            -- the seconds pass only while the film does
            if not mp.get_property_bool("pause") and not mp.get_property_bool("core-idle") then nextLeft = nextLeft - (now() - nextSeen) end
            nextSeen = now()
            if nextLeft <= 0 then skipIntro(); hideSkip(); return end
            label = label .. " (" .. math.ceil(nextLeft) .. ")"
        end
    end
    local s = H / REF_H
    local w, h = 230 * s, 62 * s
    local x, y = W - 40 * s - w, H - 235 * s
    local p = mp.get_property_native("mouse-pos")
    local over = p and p.x >= x and p.x <= x + w and p.y >= y and p.y <= y + h
    skipBox = { x1 = x, y1 = y, x2 = x + w, y2 = y + h }
    skipOverlay.res_x, skipOverlay.res_y = W, H
    skipOverlay.data = drawing(roundRect(x, y, w, h, 10 * s), over and GOLD or WHITE, over and "00" or "18") .. "\n"
        .. styled(label, x + w / 2, y + h / 2, 27 * s, 5, "000000", true)
        .. (nextLeft and ("\n" .. text("Esc להישאר בכתוביות", x + w / 2, y + h + 30 * s, 19 * s, 2, false)) or "")
    skipOverlay:update()
end

local function show()
    shownAt = now()
    visible = true
    draw()
end

local function hide()
    if visible then
        visible = false
        overlay:remove()
        clearPicture()
        syncThumbs({})
        hideLogo()
    end
end

-- a tick a few times a second: keeps the time and the picture moving, and hides the controls when they are due to
local function tick()
    pump()
    drawSkip()
    watchEnhance()
    night.watch()
    local paused = mp.get_property_bool("pause")
    if visible and not paused and not menuOpen and now() - shownAt > HIDE_AFTER then hide(); return end
    if visible then draw() end
end
mp.add_periodic_timer(0.2, tick)

-- moving the mouse shows the controls
mp.observe_property("mouse-pos", "native", function(_, p)
    if not p then return end
    if lastMouse and (lastMouse.x ~= p.x or lastMouse.y ~= p.y) then show(); night.awake() end
    lastMouse = p
end)

-- a click: a button, a place on the seek bar, or the picture itself, which stops or resumes the film
mp.add_forced_key_binding("MBTN_LEFT", "hanagan-click", function()
    local asked = night.asked
    night.awake()
    if asked then return end
    local at = mp.get_property_native("mouse-pos")
    if skipBox and at and at.x >= skipBox.x1 and at.x <= skipBox.x2 and at.y >= skipBox.y1 and at.y <= skipBox.y2 then
        skipIntro()
        return
    end
    if not visible then
        -- hidden controls: a click on the picture shows them and stops or resumes the film; a click on the bar only shows them
        show()
        local p = mp.get_property_native("mouse-pos")
        local H = mp.get_property_number("osd-height", 0) or 0
        if p and H > 0 and p.y < H * 0.88 then mp.commandv("cycle", "pause") end
        return
    end
    local p = mp.get_property_native("mouse-pos")
    if not p then return end
    show()
    for _, b in ipairs(boxes) do
        if p.x >= b.x1 and p.x <= b.x2 and p.y >= b.y1 and p.y <= b.y2 then
            if b.seek then
                local dur = mp.get_property_number("duration") or 0
                if dur > 0 then
                    local f = math.min(1, math.max(0, (p.x - b.sx1) / (b.sx2 - b.sx1)))
                    mp.commandv("seek", tostring(f * dur), "absolute")
                end
            elseif b.volume then
                local f = math.min(1, math.max(0, (p.x - b.vx1) / (b.vx2 - b.vx1)))
                mp.set_property("volume", tostring(ii(f * 100)))
            elseif b.action then b.action() end
            return
        end
    end
    if menuOpen then menuOpen = false; draw(); return end
    mp.commandv("cycle", "pause") -- a click on the picture itself stops or resumes it
end)

-- the mouse wheel scrolls the open list of tracks; otherwise it changes the volume as before
mp.add_forced_key_binding("WHEEL_UP", "hanagan-wheel-up", function()
    if menuOpen then menuScroll = menuScroll - 1; draw() else mp.command("add volume 5") end
end)
mp.add_forced_key_binding("WHEEL_DOWN", "hanagan-wheel-down", function()
    if menuOpen then menuScroll = menuScroll + 1; draw() else mp.command("add volume -5") end
end)

mp.register_script_message("hanagan-show", show)
mp.register_event("file-loaded", function()
    shownPicture = nil
    pictures = {}
    pictureCount = 0
    sweepPos = 0
    fileGen = fileGen + 1
    hoverQueue = {}
    hideSkip()
    if enhance then if mp.get_property("current-vo") == "gpu-next" or not mp.get_property("current-vo") then setEnhance(true) else enhance = false end end
    intro, credits, introFile, introAsk, nextStay, timesFrom = nil, nil, nil, nil, false, {}
    local n = mp.get_property_number("playlist-pos")
    local ep = n and episodes[n + 1]
    if ep and (tonumber(ep.episode) or 0) > 0 then
        introAsk = tostring(math.floor(n))
    end
    show()
    if now() - night.touched < 8 then mp.add_timeout(1.5, night.awake) end -- the viewer chose this one; a moment later its place is known
end)
mp.observe_property("pause", "bool", function() if visible then draw() end end)
