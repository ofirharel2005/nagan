-- Runs inside mpv: other address when one fails, resume position, reconnecting live channels, Hebrew messages.
local utils = require "mp.utils"
local function read(name) local f = assert(io.open(name, "rb")); local s = f:read("*a"); f:close(); return s end
local req = utils.parse_json(read("items.json"))
-- failed: playlist place of an item that could not be opened; blank: show the message screen for it
local failed, blank
local positions, last, current, tried, broken, visited = {}, nil, nil, 1, false, {}
local ERROR_SCREEN = "black.png"

local function save()
    if not last then return end
    local f = io.open("result.json", "wb")
    if not f then return end
    -- an empty Lua table would be written as [], which the interface also accepts
    local text = utils.format_json({ last = last, positions = positions }) -- also returns an error value
    f:write(text); f:close()
end

mp.add_hook("on_load", 50, function()
    if failed then -- mpv moves on after a failure: go back and show the message instead of racing through the list
        local to = failed
        failed, blank = nil, true
        mp.commandv("playlist-play-index", tostring(to))
        return
    end
    current = req.items[(mp.get_property_number("playlist-pos") or 0) + 1]
    tried, broken = 1, blank or false
    blank = nil
    if not current then return end
    last = current.key
    mp.set_property("file-local-options/force-media-title", current.title)
    mp.set_property("user-data/hanagan/show", current.show or current.title or "")
    mp.set_property("user-data/hanagan/line2", current.line2 or "")
    if broken then mp.set_property("stream-open-filename", ERROR_SCREEN); return end
    -- the saved place counts once; coming back later in the same session continues from the newest one
    local from = positions[current.key] and positions[current.key].pos or (current.start or 0)
    local p = positions[current.key]
    if p and p.dur - p.pos < 1000 then from = 0 end
    if not req.live and from > 0 then mp.set_property("file-local-options/start", tostring(from / 1000)) end
end)

mp.add_hook("on_load_fail", 50, function()
    if not current or broken then return end
    tried = tried + 1
    if current.urls[tried] then mp.set_property("stream-open-filename", current.urls[tried]) end
end)

mp.register_event("file-loaded", function()
    if broken then
        mp.osd_message("הניגון נכשל. ייתכן שהשידור לא זמין או שהמנוי פתוח במכשיר אחר.\nלניסיון נוסף: R\nלחזרה לרשימה: Esc", 86400)
    elseif current then
        mp.osd_message(current.title .. (visited.any and "" or "\nלחזרה לרשימה: Esc"), 3)
        visited.any = true
    end
end)

-- the next episode was chosen at the closing credits: this one counts as watched to its end
local done
mp.register_script_message("hanagan-done", function()
    local p = current and positions[current.key]
    if p then p.pos = p.dur; done = current.key end
end)
mp.register_event("start-file", function() done = nil end)

mp.observe_property("time-pos", "number", function(_, t)
    if req.live or broken or not current or not t or done == current.key then return end
    local d = mp.get_property_number("duration")
    if d and d > 0 then positions[current.key] = { pos = math.floor(t * 1000), dur = math.floor(d * 1000) } end
end)
mp.add_periodic_timer(10, save)

mp.register_event("end-file", function(e)
    local p = current and positions[current.key]
    if e.reason == "eof" and p and not broken then p.pos = p.dur end
    if e.reason == "error" and not broken and current then
        for i, item in ipairs(req.items) do if item == current then failed = i - 1 end end
    end
    save()
end)
local begun = false
mp.register_event("start-file", function() begun = true end)
mp.observe_property("idle-active", "bool", function(_, idle)
    if not idle or not begun then return end
    if failed then -- it was the last one in the list
        local to = failed
        failed, blank = nil, true
        mp.commandv("playlist-play-index", tostring(to))
    else mp.command("quit") end
end)
mp.register_event("shutdown", save)

local function reload() mp.commandv("playlist-play-index", "current") end
-- a live stream only "ends" when the server drops it
mp.observe_property("eof-reached", "bool", function(_, ended)
    if ended and req.live and not broken then mp.add_timeout(1, function()
        if mp.get_property_bool("eof-reached") then mp.set_property_bool("pause", false); reload() end
    end) end
end)
mp.register_script_message("hanagan-retry", function() if broken then mp.osd_message("", 0); reload() end end)
mp.register_script_message("hanagan-up", function() mp.command(req.live and "playlist-next" or "add volume 5") end)
mp.register_script_message("hanagan-down", function() mp.command(req.live and "playlist-prev" or "add volume -5") end)
