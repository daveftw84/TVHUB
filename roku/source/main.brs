' TV Hub Receiver for Roku: plays what the TV Hub phone app sends (a live channel, a Plex movie or episode,
' a video). The phone finds this Roku on the Wi-Fi and launches it with what to play.
sub Main(args as Dynamic)
    screen = CreateObject("roSGScreen")
    port = CreateObject("roMessagePort")
    screen.setMessagePort(port)
    scene = screen.CreateScene("MainScene")
    screen.show()
    if args <> invalid and args.url <> invalid then scene.request = args

    input = CreateObject("roInput")
    input.setMessagePort(port)
    while true
        msg = wait(0, port)
        t = type(msg)
        if t = "roSGScreenEvent" and msg.isScreenClosed() then return
        ' Sent again while running: play the new thing.
        if t = "roInputEvent" then
            info = msg.getInfo()
            if info <> invalid and info.url <> invalid then scene.request = info
        end if
    end while
end sub
