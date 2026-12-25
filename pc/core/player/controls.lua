-- Player controls in the same look as the TV player: the title at the top, and at the bottom a seek bar with the time and a row of buttons.
-- Moving the mouse onto the seek bar shows the time and a small picture of that second.
-- The built-in mpv controls are turned off (--osc=no); this file draws its own and works with the mouse.
local utils = require "mp.utils"

local HIDE_AFTER = 2.5 -- seconds the controls stay after the mouse last moved (they stay while paused)
local PW, PH = 256, 144 -- size of the picture of a second
local CACHE_MAX = 2000  -- pictures kept on disk for one film
local SWEEP_STEP = 5    -- a picture every 5 seconds is made in the background, so the bar fills up quickly

local overlay = mp.create_osd_overlay("ass-events")
local visible, shownAt, lastMouse = false, 0, nil
local menuOpen = false -- the list of subtitles and audio tracks is open
local boxes = {}        -- clickable places from the last drawing
local pictures = {}     -- second -> raw picture data, or "loading"
local pictureCount = 0
local shownPicture = nil
local sweepPos = 0

-- the bundled mpv runs for the pictures: its path comes from the player's request file
local exe = "mpv"
do
    local f = io.open("items.json", "rb")
    if f then
        local req = utils.parse_json(f:read("*a") or "") or {}
        f:close()
        if req.exe then exe = req.exe end
    end
end

local function now() return mp.get_time() end

local function fmt(t)
    t = math.max(0, math.floor(t or 0))
    local h, m, s = math.floor(t / 3600), math.floor(t % 3600 / 60), t % 60
    if h > 0 then return string.format("%d:%02d:%02d", h, m, s) end
    return string.format("%02d:%02d", m, s)
end

-- ASS drawing helpers (coordinates in pixels of the screen)
local function rect(x, y, w, h)
    return string.format("m %d %d l %d %d l %d %d l %d %d ", x, y, x + w, y, x + w, y + h, x, y + h)
end
-- a triangle that points right (dir 1) or left (dir -1)
local function tri(x, y, w, h, dir)
    if dir > 0 then return string.format("m %d %d l %d %d l %d %d ", x, y, x + w, y + h / 2, x, y + h) end
    return string.format("m %d %d l %d %d l %d %d ", x + w, y, x, y + h / 2, x + w, y + h)
end

local function icon(kind, x, y, s)
    if kind == "play" then return tri(x + s * 0.12, y, s * 0.8, s, 1)
    elseif kind == "pause" then return rect(x + s * 0.18, y, s * 0.24, s) .. rect(x + s * 0.58, y, s * 0.24, s)
    elseif kind == "back" then return tri(x + s * 0.5, y, s * 0.45, s, -1) .. tri(x + s * 0.05, y, s * 0.45, s, -1)
    elseif kind == "fwd" then return tri(x + s * 0.05, y, s * 0.45, s, 1) .. tri(x + s * 0.5, y, s * 0.45, s, 1)
    elseif kind == "full" then
        local t = math.max(2, math.floor(s * 0.12))
        return rect(x, y, s, t) .. rect(x, y + s - t, s, t) .. rect(x, y, t, s) .. rect(x + s - t, y, t, s)
    end
    return ""
end

local function drawing(path, color, alpha)
    return string.format("{\\an7\\pos(0,0)\\bord0\\shad0\\1c&H%s&\\1a&H%s&\\p1}%s{\\p0}", color, alpha, path)
end

local menuScroll = 0
local function colored(str, x, y, size, anchor, color)
    return string.format("{\\an%d\\pos(%d,%d)\\fs%d\\bord0\\shad0\\1c&H%s&}%s", anchor, x, y, size, color, str)
end

local function text(str, x, y, size, anchor)
    return string.format("{\\an%d\\pos(%d,%d)\\fs%d\\bord2\\shad0\\1c&HFFFFFF&\\3c&H000000&}%s", anchor, x, y, size, str)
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

local function barHeight(H) return math.max(4, math.floor(H * 0.008)) end

-- the picture is drawn by mpv itself, on overlay number 7
local function clearPicture()
    if shownPicture then mp.commandv("overlay-remove", "7") end
    shownPicture = nil
end

local function draw()
    local W, H = mp.get_osd_size()
    if not W or W <= 0 or not H or H <= 0 then return end
    overlay.res_x, overlay.res_y = W, H
    boxes = {}
    local out = {}
    local s = math.floor(H * 0.05)              -- icon size
    local row = math.floor(H - H * 0.085)        -- top of the button row
    local track = math.floor(H - H * 0.135)      -- seek bar line
    local th = barHeight(H)
    local x1, x2 = math.floor(W * 0.03), math.floor(W * 0.97)

    -- darker band at the bottom and at the top, like the TV player
    out[#out + 1] = drawing(rect(0, math.floor(H * 0.72), W, H - math.floor(H * 0.72)), "000000", "58")
    out[#out + 1] = drawing(rect(0, 0, W, math.floor(H * 0.14)), "000000", "8C")

    local dur = mp.get_property_number("duration") or 0
    local pos = mp.get_property_number("time-pos") or 0
    local frac = dur > 0 and math.min(1, pos / dur) or 0
    local p = mp.get_property_native("mouse-pos")

    -- seek bar: a grey line, the played part in white, and a knob
    out[#out + 1] = drawing(rect(x1, track, x2 - x1, th), "888888", "50")
    local px = x1 + math.floor((x2 - x1) * frac)
    out[#out + 1] = drawing(rect(x1, track, px - x1, th), "FFFFFF", "00")
    local knob = th * 3
    out[#out + 1] = drawing(rect(px - math.floor(knob / 2), track + math.floor(th / 2) - math.floor(knob / 2), knob, knob), "FFFFFF", "00")
    local reach = math.floor(H * 0.025)
    boxes[#boxes + 1] = { x1 = x1, y1 = track - reach, x2 = x2, y2 = track + th + reach, seek = true }

    -- the place under the mouse: a marker, the time, and the picture of that second
    local hovering = visible and dur > 0 and p and p.x >= x1 and p.x <= x2 and p.y >= track - reach and p.y <= track + th + reach
    if hovering then
        local t = (p.x - x1) / (x2 - x1) * dur
        local sec = math.floor(t)
        local py = track - PH - 60
        local pxl = math.min(x2 - PW, math.max(x1, p.x - math.floor(PW / 2)))
        out[#out + 1] = drawing(rect(p.x - 1, track - th * 2, 2, th * 4), "FFFFFF", "00")
        out[#out + 1] = text(fmt(t), math.floor(pxl + PW / 2), py + PH + 24, math.floor(H * 0.03), 8)
        if not pictures[sec] or pictures[sec] == "loading" then makePicture(sec) end
        local file = nearestFile(sec)
        if file then
            local key = file .. ":" .. math.floor(pxl) .. ":" .. math.floor(py)
            if shownPicture ~= key then
                mp.commandv("overlay-add", "7", tostring(math.floor(pxl)), tostring(math.floor(py)), file, "0", "bgra", tostring(PW), tostring(PH), tostring(PW * 4))
                shownPicture = key
            end
        else
            clearPicture()
        end
    else
        clearPicture()
    end

    -- buttons on the left: back 10 s, play or pause, forward 30 s, then the time
    local bx = x1
    local function button(kind, action)
        out[#out + 1] = drawing(icon(kind, bx, row, s), "FFFFFF", "00")
        boxes[#boxes + 1] = { x1 = bx - s * 0.3, y1 = row - s * 0.3, x2 = bx + s * 1.3, y2 = row + s * 1.3, action = action }
        bx = bx + math.floor(s * 1.6)
    end
    button("back", function() mp.commandv("seek", "-10", "relative") end)
    local paused = mp.get_property_bool("pause")
    button(paused and "play" or "pause", function() mp.commandv("cycle", "pause") end)
    button("fwd", function() mp.commandv("seek", "30", "relative") end)
    out[#out + 1] = text(fmt(pos) .. " / " .. fmt(dur), bx + math.floor(s * 0.3), row + math.floor(s / 2), math.floor(H * 0.032), 4)

    -- buttons on the right: subtitles and full screen
    local rx = x2
    boxes[#boxes + 1] = { x1 = rx - s - s * 0.3, y1 = row - s * 0.3, x2 = rx + s * 0.3, y2 = row + s * 1.3, action = function() mp.commandv("cycle", "fullscreen") end }
    out[#out + 1] = drawing(icon("full", rx - s, row, s), "FFFFFF", "00")
    rx = rx - s - math.floor(s * 1.6)
    out[#out + 1] = text("שפות", rx, row + math.floor(s / 2), math.floor(H * 0.032), 5)
    boxes[#boxes + 1] = { x1 = rx - s * 0.9, y1 = row - s * 0.3, x2 = rx + s * 0.9, y2 = row + s * 1.3, action = function() menuOpen = not menuOpen; draw() end }

    -- the subtitle and audio tracks of the film: a compact panel above the buttons, the chosen track in the app's gold
    if menuOpen then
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
        local anySub = false
        for _, t in ipairs(subs) do if t.selected then anySub = true end end
        local lines = { { text = "כתוביות", header = true } }
        lines[#lines + 1] = { text = "ללא כתוביות", on = not anySub, action = function() mp.set_property("sid", "no") end }
        for _, t in ipairs(subs) do
            local id = t.id
            lines[#lines + 1] = { text = label(t, "כתובית"), on = t.selected, action = function() mp.set_property("sid", id) end }
        end
        lines[#lines + 1] = { text = "שמע (דיבוב)", header = true }
        for _, t in ipairs(auds) do
            local id = t.id
            lines[#lines + 1] = { text = label(t, "שמע"), on = t.selected, action = function() mp.set_property("aid", id) end }
        end
        local GOLD, PANEL = "44B5F2", "19170E"                -- the app's gold and dark panel colour, in ASS order
        local rowH = math.floor(H * 0.04)
        local fs = math.floor(H * 0.024)
        local pad = math.floor(H * 0.012)
        local pw = math.floor(H * 0.36)
        local maxRows = math.floor(H * 0.5 / rowH)            -- never more than about half the screen high
        local px1, px2 = x2 - pw, x2
        local shown = lines
        if #lines > maxRows then
            local body = maxRows - 2
            if menuScroll > #lines - body then menuScroll = #lines - body end
            if menuScroll < 0 then menuScroll = 0 end
            shown = { { text = "▲", arrow = true, action = function() menuScroll = menuScroll - 3 end } }
            for i = menuScroll + 1, menuScroll + body do shown[#shown + 1] = lines[i] end
            shown[#shown + 1] = { text = "▼", arrow = true, action = function() menuScroll = menuScroll + 3 end }
        end
        local contentH = rowH * #shown + pad * 2
        local pbot = row - math.floor(H * 0.02)
        local ptop = pbot - contentH
        out[#out + 1] = drawing(rect(px1, ptop, pw, contentH), PANEL, "28")
        for i, ln in ipairs(shown) do
            local y0 = ptop + pad + rowH * (i - 1)
            local yc = math.floor(y0 + rowH / 2)
            if ln.arrow then
                out[#out + 1] = colored(ln.text, math.floor((px1 + px2) / 2), yc, fs, 5, "FFFFFF")
                local act = ln.action
                boxes[#boxes + 1] = { x1 = px1, y1 = y0, x2 = px2, y2 = y0 + rowH, action = function() act(); draw() end }
            elseif ln.header then
                out[#out + 1] = colored(ln.text, px2 - pad, yc, math.floor(fs * 0.9), 6, GOLD)
                out[#out + 1] = drawing(rect(px1 + pad, y0 + rowH - 2, pw - pad * 2, 1), GOLD, "80")
            else
                if ln.on then
                    out[#out + 1] = drawing(rect(px1 + math.floor(pad / 2), y0 + math.floor(rowH * 0.12), pw - pad, math.floor(rowH * 0.76)), GOLD, "66")
                    out[#out + 1] = drawing(rect(px1 + pad, yc - math.floor(H * 0.005), math.floor(H * 0.01), math.floor(H * 0.01)), GOLD, "00")
                end
                out[#out + 1] = colored(ln.text, px2 - pad * 2, yc, fs, 6, "FFFFFF")
                local act = ln.action
                boxes[#boxes + 1] = { x1 = px1, y1 = y0, x2 = px2, y2 = y0 + rowH, action = function() act(); menuOpen = false; draw() end }
            end
        end
    end

    -- title at the top, centred
    local title = mp.get_property("media-title") or ""
    if title ~= "" then out[#out + 1] = text(title, math.floor(W / 2), math.floor(H * 0.06), math.floor(H * 0.035), 8) end

    overlay.data = table.concat(out, "\n")
    overlay:update()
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
                local W = mp.get_osd_size()
                local dur = mp.get_property_number("duration") or 0
                if dur > 0 then
                    local f = math.min(1, math.max(0, (p.x - W * 0.03) / (W * 0.94)))
                    mp.commandv("seek", tostring(f * dur), "absolute")
                end
            elseif b.action then b.action() end
            return
        end
    end
    if menuOpen then menuOpen = false; draw() end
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
