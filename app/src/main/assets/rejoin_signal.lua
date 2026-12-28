-- VIP Rejoin: put this in Delta's auto exec folder.
-- Tells the VIP Rejoin app you're in game every 5 seconds, or that you got disconnected.
local BASE = "http://127.0.0.1:8765/"
local httpRequest = request or http_request or (syn and syn.request)
if not httpRequest then return warn("[Rejoin] No request function") end

local env = getgenv and getgenv() or _G
local session = {}
env.RejoinSignal = session

local warned = false
local function send(name)
    local ok, res = pcall(httpRequest, { Url = BASE .. name, Method = "GET" })
    local worked = ok and type(res) == "table" and res.StatusCode == 200
    if not worked and not warned then
        warned = true
        warn("[Rejoin] Can't reach the app. Is it started? " .. tostring(ok and "" or res))
    end
    return worked
end

send("loading") -- the game opened, even if it is still loading
local kicked = false
local function onDisconnect()
    if kicked then return end
    kicked = true
    for _ = 1, 5 do
        if env.RejoinSignal ~= session or send("kicked") then return end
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
local player = game:GetService("Players").LocalPlayer
if not player.Character then player.CharacterAdded:Wait() end

while env.RejoinSignal == session and not kicked do
    send("alive")
    task.wait(5)
end
