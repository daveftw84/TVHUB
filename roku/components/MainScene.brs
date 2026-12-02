sub init()
    m.video = m.top.findNode("video")
    m.title = m.top.findNode("title")
    m.hint = m.top.findNode("hint")
    m.video.observeField("state", "onState")
    m.hideTimer = CreateObject("roSGNode", "Timer")
    m.hideTimer.duration = 5
    m.hideTimer.observeField("fire", "onHide")
    m.top.setFocus(true)
end sub

' What to play: url, title, format (hls, dash, mp4, mkv), startMs.
sub onRequest()
    r = m.top.request
    if r = invalid or r.url = invalid then return
    content = CreateObject("roSGNode", "ContentNode")
    content.url = r.url
    content.title = r.title
    fmt = r.format
    if fmt = invalid or fmt = "" then fmt = guessFormat(r.url)
    content.streamFormat = fmt
    m.video.content = content
    m.video.visible = true
    m.video.setFocus(true)
    m.video.control = "play"
    if r.startMs <> invalid and Val(r.startMs) > 0 then m.video.seek = Val(r.startMs) / 1000
    m.title.text = r.title
    m.title.visible = true
    m.hideTimer.control = "start"
end sub

function guessFormat(u as String) as String
    l = LCase(u)
    if Instr(1, l, ".m3u8") > 0 or Instr(1, l, "/hls/") > 0 then return "hls"
    if Instr(1, l, ".mpd") > 0 then return "dash"
    if Instr(1, l, ".mkv") > 0 then return "mkv"
    if Instr(1, l, ".mp3") > 0 then return "mp3"
    return "mp4"
end function

sub onHide()
    m.title.visible = false
end sub

sub onState()
    s = m.video.state
    if s = "error" then
        m.video.visible = false
        m.hint.text = "Couldn't play that here (" + m.video.errorMsg + "). Live channels need HLS: in TV Hub on the phone turn on Settings > Player > Force HLS."
    else if s = "finished" then
        m.video.visible = false
        m.hint.text = "Done. Cast something else from TV Hub on your phone."
    end if
end sub

function onKeyEvent(key as String, press as Boolean) as Boolean
    if not press then return false
    if key = "back" and m.video.visible then
        m.video.control = "stop"
        m.video.visible = false
        m.hint.text = "Ready. Cast something from TV Hub on your phone."
        return true
    end if
    return false
end function
