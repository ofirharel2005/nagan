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
local boxes = {}        -- clickable places from the last drawing
local pictures = {}     -- second -> raw picture data, or "loading"
local pictureCount = 0
local shownPicture = nil
local sweepPos = 0

-- the playlist of this player (the episodes of a series), for the episodes panel
local episodes = {}
-- the bundled mpv runs for the pictures: its path comes from the player's request file
local exe = "mpv"
do
    local f = io.open("items.json", "rb")
    if f then
        local req = utils.parse_json(f:read("*a") or "") or {}
        f:close()
        if req.exe then exe = req.exe end
        episodes = req.items or {}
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
    elseif kind == "cloud" then
        return circle(cx - sz * 0.22, cy + sz * 0.06, sz * 0.22) .. circle(cx + sz * 0.05, cy - sz * 0.1, sz * 0.3)
            .. circle(cx + sz * 0.3, cy + sz * 0.08, sz * 0.2) .. rect(cx - sz * 0.42, cy + sz * 0.06, sz * 0.84, sz * 0.26)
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
local THUMB_W, THUMB_H = 128, 72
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

-- the episodes of the list being played, in a panel on the right: a picture and the episode, the one that plays is in gold,
-- and a click on another plays it. The panel's background leaves a gap for each picture, so the picture is not dimmed.
local function episodesPanel(W, H, out)
    boxes = {}
    local pw = math.floor(W * 0.36)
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

    local rowH = math.max(math.floor(H * 0.056), THUMB_H + 12)
    local fs = math.floor(H * 0.026)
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
        local label = (e.line2 and e.line2 ~= "") and e.line2 or (e.title or "")
        out[#out + 1] = colored(label, px2 - pad, math.floor(y0 + rowH / 2), fs, 6, WHITE)
        local target = idx - 1
        boxes[#boxes + 1] = { x1 = px1, y1 = y0, x2 = px2, y2 = y0 + rowH, action = function() mp.commandv("playlist-play-index", tostring(target)); menuOpen = false; redraw() end }
    end
    local endY = top + rowH * drawn
    if endY < H then out[#out + 1] = drawing(rect(px1, endY, pw, H - endY), BG, BGA) end
    syncThumbs(spec)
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
    if title ~= "" then out[#out + 1] = text(title, L(24), B(895), 30 * s, 4, true) end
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

    -- the buttons under the bar: a gold play button, then the icons
    local cy = B(1020)
    local r = 24 * s
    local pcx = L(47)
    local paused = mp.get_property_bool("pause")
    out[#out + 1] = drawing(circle(pcx, cy, r), GOLD, "00")
    out[#out + 1] = drawing(icon(paused and "play" or "pause", pcx, cy, r * 1.0), "000000", "00")
    boxes[#boxes + 1] = { x1 = pcx - r, y1 = cy - r, x2 = pcx + r, y2 = cy + r, action = function() mp.commandv("cycle", "pause") end }

    local isz = 24 * s
    local function button(kind, xr, action)
        local cx = L(xr)
        out[#out + 1] = drawing(icon(kind, cx, cy, isz), WHITE, "00")
        boxes[#boxes + 1] = { x1 = cx - isz * 0.8, y1 = cy - isz * 0.8, x2 = cx + isz * 0.8, y2 = cy + isz * 0.8, action = action }
    end
    local function toast() mp.osd_message("לא זמין במחשב", 2) end
    -- one list at a time: a button opens its list, the same button again closes it
    local function toggleMenu(kind)
        if menuOpen == kind then menuOpen = false else menuOpen = kind end
        menuScroll = 0
        if menuOpen == "episodes" then menuScroll = math.max(0, (mp.get_property_number("playlist-pos", 0) or 0) - 2) end
        draw()
    end
    button("pip", 105, function() mp.commandv("cycle", "ontop") end)
    button("speed", 163, function() toggleMenu("speed") end)
    button("cc", 221, function() toggleMenu("subs") end)
    button("audio", 279, function() toggleMenu("audio") end)
    button("cloud", 337, toast)
    button("copy", 395, function()
        if #episodes > 1 then toggleMenu("episodes") else mp.osd_message("אין פרקים נוספים בניגון הזה", 2) end
    end)
    button("info", 453, function() mp.osd_message(mp.get_property("filename") or "", 3) end)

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
        out[#out + 1] = drawing(icon(kind, cx, ty0, tsz), WHITE, "00")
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
        local lines = {}
        if menuOpen == "speed" then
            lines[1] = { text = "מהירות ניגון", header = true }
            local cur = mp.get_property_number("speed", 1)
            for _, v in ipairs({ 0.5, 0.75, 1, 1.25, 1.5, 2 }) do
                lines[#lines + 1] = { text = v .. "x", on = math.abs(cur - v) < 0.01, action = function() mp.set_property("speed", v) end }
            end
        else
            local tracks = mp.get_property_native("track-list") or {}
            local subs, auds = {}, {}
            for _, t in ipairs(tracks) do
                if t.type == "sub" then subs[#subs + 1] = t elseif t.type == "audio" then auds[#auds + 1] = t end
            end
            local function label(t, fallback)
                local parts = {}
                if t.title and t.title ~= "" then parts[#parts + 1] = t.title end
                if t.lang and t.lang ~= "" then parts[#parts + 1] = t.lang end
                if #parts == 0 then parts[1] = fallback .. " " .. tostring(t.id) end
                return table.concat(parts, " - ")
            end
            if menuOpen == "subs" then
                local anySub = false
                for _, t in ipairs(subs) do if t.selected then anySub = true end end
                lines[#lines + 1] = { text = "כתוביות", header = true }
                lines[#lines + 1] = { text = "ללא כתוביות", on = not anySub, action = function() mp.set_property("sid", "no") end }
                for _, t in ipairs(subs) do
                    local id = t.id
                    lines[#lines + 1] = { text = label(t, "כתובית"), on = t.selected, action = function() mp.set_property("sid", id) end }
                end
            else
                lines[#lines + 1] = { text = "שמע (דיבוב)", header = true }
                for _, t in ipairs(auds) do
                    local id = t.id
                    lines[#lines + 1] = { text = label(t, "שמע"), on = t.selected, action = function() mp.set_property("aid", id) end }
                end
            end
        end
        local PANEL = "19170E"
        local rowH = math.floor(H * 0.04)
        local fs = math.floor(H * 0.024)
        local pad = math.floor(H * 0.012)
        local pw = math.floor(H * 0.36)
        local maxRows = math.floor(H * 0.5 / rowH)            -- never more than about half the screen high
        local anchorX = ({ speed = 163, subs = 221, audio = 279 })[menuOpen] or 279
        local px1 = math.max(8, math.min(W - pw - 8, L(anchorX) - pw / 2))
        local px2 = px1 + pw
        local shown = lines
        if #lines > maxRows then                             -- a window of the list, moved with the mouse wheel
            if menuScroll > #lines - maxRows then menuScroll = #lines - maxRows end
            if menuScroll < 0 then menuScroll = 0 end
            shown = {}
            for i = menuScroll + 1, menuScroll + maxRows do shown[#shown + 1] = lines[i] end
        end
        local contentH = rowH * #shown + pad * 2
        local pbot = cy - 30 * s
        local ptop = pbot - contentH
        out[#out + 1] = drawing(rect(px1, ptop, pw, contentH), PANEL, "28")
        for i, ln in ipairs(shown) do
            local y0 = ptop + pad + rowH * (i - 1)
            local yc = math.floor(y0 + rowH / 2)
            if ln.header then
                out[#out + 1] = colored(ln.text, px2 - pad, yc, math.floor(fs * 0.9), 6, GOLD)
                out[#out + 1] = drawing(rect(px1 + pad, y0 + rowH - 2, pw - pad * 2, 1), GOLD, "80")
            else
                if ln.on then
                    out[#out + 1] = drawing(rect(px1 + math.floor(pad / 2), y0 + math.floor(rowH * 0.12), pw - pad, math.floor(rowH * 0.76)), GOLD, "66")
                    out[#out + 1] = drawing(rect(px1 + pad, yc - math.floor(H * 0.005), math.floor(H * 0.01), math.floor(H * 0.01)), GOLD, "00")
                end
                out[#out + 1] = colored(ln.text, px2 - pad * 2, yc, fs, 6, WHITE)
                local act = ln.action
                boxes[#boxes + 1] = { x1 = px1, y1 = y0, x2 = px2, y2 = y0 + rowH, action = function() act(); menuOpen = false; draw() end }
            end
        end
    end

    if menuOpen ~= "episodes" then syncThumbs({}) end
    overlay.data = table.concat(out, "\n")
    overlay:update()
end
redraw = draw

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
    end
end

-- a tick a few times a second: keeps the time and the picture moving, and hides the controls when they are due to
local function tick()
    pump()
    local paused = mp.get_property_bool("pause")
    if visible and not paused and not menuOpen and now() - shownAt > HIDE_AFTER then hide(); return end
    if visible then draw() end
end
mp.add_periodic_timer(0.2, tick)

-- moving the mouse shows the controls
mp.observe_property("mouse-pos", "native", function(_, p)
    if not p then return end
    if lastMouse and (lastMouse.x ~= p.x or lastMouse.y ~= p.y) then show() end
    lastMouse = p
end)

-- a click: a button, a place on the seek bar, or nothing when the controls are not shown
mp.add_forced_key_binding("MBTN_LEFT", "hanagan-click", function()
    if not visible then show(); return end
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
    if menuOpen then menuOpen = false; draw() end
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
    show()
end)
mp.observe_property("pause", "bool", function() if visible then draw() end end)
