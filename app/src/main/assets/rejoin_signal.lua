-- VIP Rejoin: put this in Delta's auto exec folder.
-- Tells the VIP Rejoin app you're in game every 5 seconds, or that you got disconnected or froze.
local BASE = "http://127.0.0.1:8765/"
local httpRequest = request or http_request or (syn and syn.request)
if not httpRequest then return warn("[Rejoin] No request function") end

local env = getgenv and getgenv() or _G
local session = {}
env.RejoinSignal = session

-- Says which account this is, so the app can tell several Robloxes apart
local Players = game:GetService("Players")
while not Players.LocalPlayer do task.wait() end
local who = "?s=" .. math.random(1, 1e9) .. "&u=" .. Players.LocalPlayer.Name

local warned = false
local function send(name)
    local ok, res = pcall(httpRequest, { Url = BASE .. name .. who, Method = "GET" })
    local worked = ok and type(res) == "table" and res.StatusCode == 200
    if not worked and not warned then
        warned = true
        warn("[Rejoin] Can't reach the app. Is it started? " .. tostring(ok and "" or res))
    end
    return worked
end

send("loading") -- the game opened, even if it is still loading
local kicked = false
local function onDisconnect(why)
    if kicked then return end
    kicked = true
    for _ = 1, 5 do
        if env.RejoinSignal ~= session or send(why or "kicked") then return end
        task.wait(2)
    end
end

-- Roblox shows its "Disconnected" box here when you get kicked or lose connection
task.spawn(pcall, function()
    local overlay = game:GetService("CoreGui"):WaitForChild("RobloxPromptGui", 10):WaitForChild("promptOverlay", 10)
    overlay.ChildAdded:Connect(function(child)
        if child.Name == "ErrorPrompt" then onDisconnect() end
    end)
    if overlay:FindFirstChild("ErrorPrompt") then task.spawn(onDisconnect) end
end)

if not game:IsLoaded() then game.Loaded:Wait() end
local player = Players.LocalPlayer
if not player.Character then player.CharacterAdded:Wait() end

-- Nothing coming in from the server for 30 seconds means the game is frozen, even if it still looks open
local stats = game:GetService("Stats")
local lastData
local function isFrozen()
    local ok, rate = pcall(function() return stats.DataReceiveKbps end)
    if not ok or type(rate) ~= "number" then return false end
    if rate > 0.01 then lastData = os.clock() end
    return lastData ~= nil and os.clock() - lastData > 30
end

while env.RejoinSignal == session and not kicked do
    if isFrozen() then return onDisconnect("frozen") end
    send("alive")
    task.wait(5)
end
