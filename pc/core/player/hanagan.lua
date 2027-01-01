-- Runs inside mpv: other address when one fails, resume position, reconnecting live channels, Hebrew messages.
local utils = require "mp.utils"
local function read(name) local f = assert(io.open(name, "rb")); local s = f:read("*a"); f:close(); return s end
local req = utils.parse_json(read("items.json"))
-- failed: playlist place of an item that could not be opened; blank: show the message screen for it
local failed, blank, again -- again: it is not a failure, only the other copy of the film did not open
local positions, last, current, tried, broken, visited = {}, nil, nil, 1, false, {}
local ERROR_SCREEN = "black.png"
local returned = false
local picked, chosen = req.picked ~= "" and req.picked or nil, {} -- the copy of the film the viewer chose (none: the one of this entry), and the addresses to try
local awake, alone, slept = nil, {}, nil -- the last place where someone was surely awake, and the episodes that began after it

local function save()
    if not last then return end
    local f = io.open("result.json", "wb")
    if not f then return end
    -- an empty Lua table would be written as [], which the interface also accepts
    local text = utils.format_json({ last = last, positions = positions, slept = slept, picked = picked or "" }) -- also returns an error value
    f:write(text); f:close()
end

mp.add_hook("on_load", 50, function()
    if failed then -- mpv moves on after a failure: go back and show the message instead of racing through the list
        local to = failed
        failed, blank, again = nil, not again, false
        mp.commandv("playlist-play-index", tostring(to))
        return
    end
    current = req.items[(mp.get_property_number("playlist-pos") or 0) + 1]
    tried, broken = 1, blank or false
    blank = nil
    if not current then return end
    if slept then return end
    last = current.key
    if awake and awake.key ~= current.key then alone[#alone + 1] = current.key end
    mp.set_property("file-local-options/force-media-title", current.title)
    mp.set_property("user-data/hanagan/show", current.show or current.title or "")
    mp.set_property("user-data/hanagan/line2", current.line2 or "")
    if broken then mp.set_property("stream-open-filename", ERROR_SCREEN); return end
    -- the chosen copy, when this film or episode has it; if it does not open, the one of this entry is tried after it
    chosen = { from = {} }
    local number = 1
    for i, v in ipairs(type(current.versions) == "table" and current.versions or {}) do
        if i > 1 and picked and v.id == picked then number = i; for _, u in ipairs(v.urls) do chosen[#chosen + 1] = u; chosen.from[#chosen] = i end end
    end
    for _, u in ipairs(current.urls) do chosen[#chosen + 1] = u; chosen.from[#chosen] = 1 end
    mp.set_property_number("user-data/hanagan/version", number)
    if number > 1 then mp.set_property("stream-open-filename", chosen[1]) end
    -- the saved place counts once; coming back later in the same session continues from the newest one
    local from = positions[current.key] and positions[current.key].pos or (current.start or 0)
    local p = positions[current.key]
    if p and p.dur - p.pos < 1000 then from = 0 end
    if not req.live and from > 0 then mp.set_property("file-local-options/start", tostring(from / 1000)) end
end)

mp.add_hook("on_load_fail", 50, function()
    if not current or broken then return end
    tried = tried + 1
    if not chosen[tried] then return end
    -- mpv does not go back from here to the address that is in its own list, so the first copy is opened anew
    if chosen.from[tried] == 1 and chosen.from[tried - 1] ~= 1 then picked, again, returned = nil, true, true; return end
    mp.set_property("stream-open-filename", chosen[tried])
end)

mp.register_event("file-loaded", function()
    if broken then
        mp.osd_message("הניגון נכשל. ייתכן שהשידור לא זמין או שהמנוי פתוח במכשיר אחר.\nלניסיון נוסף: R\nלחזרה לרשימה: Esc", 86400)
    elseif current then
        mp.osd_message(returned and "הגרסה הזאת לא עובדת, חזרנו לגרסה הראשונה" or current.title .. (visited.any and "" or "\nלחזרה לרשימה: Esc"), returned and 5 or 3)
        returned = false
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

-- the night mode (controls.lua) tells when someone touched the mouse or a key, and when nobody answered its question
mp.register_script_message("hanagan-awake", function()
    local p = current and positions[current.key]
    if slept or not current then return end
    local t, d = mp.get_property_number("time-pos"), mp.get_property_number("duration")
    if not p and (not t or not d) then return end
    local pos, dur = p and p.pos or math.floor(t * 1000), p and p.dur or d and math.floor(d * 1000)
    awake, alone = { key = current.key, pos = dur and pos, dur = dur }, {}
end)
mp.register_script_message("hanagan-slept", function()
    if awake and not req.live then
        for _, k in ipairs(alone) do positions[k] = nil end -- they went on alone and do not count as seen
        if awake.pos then positions[awake.key] = { pos = awake.pos, dur = awake.dur } end
        last = awake.key
    end
    slept = true
    save()
    mp.command("quit")
end)

mp.observe_property("time-pos", "number", function(_, t)
    if slept or req.live or broken or not current or not t or done == current.key then return end
    local d = mp.get_property_number("duration")
    if d and d > 0 then positions[current.key] = { pos = math.floor(t * 1000), dur = math.floor(d * 1000) } end
end)
mp.add_periodic_timer(10, save)

mp.register_event("end-file", function(e)
    local p = current and positions[current.key]
    if e.reason == "eof" and p and not broken and not slept then p.pos = p.dur end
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
        failed, blank, again = nil, not again, false
        mp.commandv("playlist-play-index", tostring(to))
    else mp.command("quit") end
end)
mp.register_event("shutdown", save)

local function reload() mp.commandv("playlist-play-index", "current") end
-- another copy of the same film was chosen: it opens at the second where this one was
mp.register_script_message("hanagan-version", function(n)
    local v = current and not broken and type(current.versions) == "table" and current.versions[tonumber(n)]
    if not v then return end
    picked = tonumber(n) > 1 and v.id or nil
    save()
    reload()
end)
-- a live stream only "ends" when the server drops it
mp.observe_property("eof-reached", "bool", function(_, ended)
    if ended and req.live and not broken then mp.add_timeout(1, function()
        if mp.get_property_bool("eof-reached") then mp.set_property_bool("pause", false); reload() end
    end) end
end)
mp.register_script_message("hanagan-retry", function() if broken then mp.osd_message("", 0); reload() end end)
mp.register_script_message("hanagan-up", function() mp.command(req.live and "playlist-next" or "add volume 5") end)
mp.register_script_message("hanagan-down", function() mp.command(req.live and "playlist-prev" or "add volume -5") end)
