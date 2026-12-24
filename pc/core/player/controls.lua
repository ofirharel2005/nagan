-- Player controls in the same look as the TV player: the title at the top, and at the bottom a seek bar with the time and a row of buttons.
-- The built-in mpv controls are turned off (--osc=no); this file draws its own and works with the mouse.
local HIDE_AFTER = 2.5 -- seconds the controls stay after the mouse last moved (they stay while paused)

local overlay = mp.create_osd_overlay("ass-events")
local visible, shownAt, lastMouse = false, 0, nil
local boxes = {} -- clickable places from the last drawing: { x1, y1, x2, y2, action }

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

local function text(str, x, y, size, anchor)
    return string.format("{\\an%d\\pos(%d,%d)\\fs%d\\bord2\\shad0\\1c&HFFFFFF&\\3c&H000000&}%s", anchor, x, y, size, str)
end

local function seekFraction(x, W)
    local x1, x2 = W * 0.03, W * 0.97
    return math.min(1, math.max(0, (x - x1) / (x2 - x1)))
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
    local th = math.max(3, math.floor(H * 0.006))
    local x1, x2 = math.floor(W * 0.03), math.floor(W * 0.97)

    -- darker band at the bottom and at the top, like the TV player
    out[#out + 1] = drawing(rect(0, math.floor(H * 0.72), W, H - math.floor(H * 0.72)), "000000", "58")
    out[#out + 1] = drawing(rect(0, 0, W, math.floor(H * 0.14)), "000000", "8C")

    local dur = mp.get_property_number("duration") or 0
    local pos = mp.get_property_number("time-pos") or 0
    local frac = dur > 0 and math.min(1, pos / dur) or 0

    -- seek bar: a grey line, the played part in white, and a round-ish knob
    out[#out + 1] = drawing(rect(x1, track, x2 - x1, th), "888888", "40")
    out[#out + 1] = drawing(rect(x1, track, math.floor((x2 - x1) * frac), th), "FFFFFF", "00")
    local kx = x1 + math.floor((x2 - x1) * frac)
    out[#out + 1] = drawing(rect(kx - math.floor(th * 1.5), track - th, th * 3, th * 3), "FFFFFF", "00")
    boxes[#boxes + 1] = { x1 = x1, y1 = track - 3 * th, x2 = x2, y2 = track + 4 * th, seek = true }

    -- buttons on the left: back 10 s, play or pause, forward 30 s, then the time
    local bx = x1
    local function button(kind, action, w)
        out[#out + 1] = drawing(icon(kind, bx, row, s), "FFFFFF", "00")
        boxes[#boxes + 1] = { x1 = bx - s * 0.3, y1 = row - s * 0.3, x2 = bx + s * 1.3, y2 = row + s * 1.3, action = action }
        bx = bx + (w or math.floor(s * 1.6))
    end
    button("back", function() mp.commandv("seek", "-10", "relative") end)
    local paused = mp.get_property_bool("pause")
    button(paused and "play" or "pause", function() mp.commandv("cycle", "pause") end)
    button("fwd", function() mp.commandv("seek", "30", "relative") end)
    out[#out + 1] = text(fmt(pos) .. " / " .. fmt(dur), bx + math.floor(s * 0.3), row + math.floor(s / 2), math.floor(H * 0.032), 4)

    -- buttons on the right: subtitles and full screen
    local rx = x2
    local fullW = s
    boxes[#boxes + 1] = { x1 = rx - fullW - s * 0.3, y1 = row - s * 0.3, x2 = rx + s * 0.3, y2 = row + s * 1.3, action = function() mp.commandv("cycle", "fullscreen") end }
    out[#out + 1] = drawing(icon("full", rx - fullW, row, s), "FFFFFF", "00")
    rx = rx - fullW - math.floor(s * 1.6)
    out[#out + 1] = text("CC", rx, row + math.floor(s / 2), math.floor(H * 0.032), 6)
    boxes[#boxes + 1] = { x1 = rx - s * 0.4, y1 = row - s * 0.3, x2 = rx + s * 0.9, y2 = row + s * 1.3, action = function() mp.commandv("cycle", "sub-visibility") end }

    -- title at the top, centred
    local title = mp.get_property("media-title") or ""
    if title ~= "" then out[#out + 1] = text(title, math.floor(W / 2), math.floor(H * 0.06), math.floor(H * 0.035), 8) end

    overlay.data = table.concat(out, "\n")
    overlay:update()
end

local function show()
    shownAt = now()
    if not visible then visible = true end
    draw()
end

local function hide()
    if visible then
        visible = false
        overlay:remove()
    end
end

-- a tick a few times a second: keeps the time moving, and hides the controls when they are due to
local function tick()
    local paused = mp.get_property_bool("pause")
    if visible and not paused and now() - shownAt > HIDE_AFTER then hide(); return end
    if visible then draw() end
end
mp.add_periodic_timer(0.25, tick)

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
                if dur > 0 then mp.commandv("seek", tostring(seekFraction(p.x, W) * dur), "absolute") end
            elseif b.action then b.action() end
            return
        end
    end
end)

mp.register_script_message("hanagan-show", show)
mp.register_event("file-loaded", show)
mp.observe_property("pause", "bool", function() if visible then draw() end end)
