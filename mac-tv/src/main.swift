import Cocoa
import WebKit

class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate, WKScriptMessageHandler {
    var window: NSWindow!
    var webView: WKWebView!
    var loginWindow: NSWindow?
    var loginWebView: WKWebView?
    var serverProcess: Process?
    let port = 18080

    func applicationDidFinishLaunching(_ notification: Notification) {
        startBackend()
        setupMenu()
        setupWindow()
        waitAndLoad()
    }

    func startBackend() {
        guard let resDir = Bundle.main.resourcePath else { return }
        let scriptPath = (resDir as NSString).appendingPathComponent("server.py")
        guard FileManager.default.fileExists(atPath: scriptPath) else { return }

        let proc = Process()
        proc.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        proc.arguments = [scriptPath]
        var env = ProcessInfo.processInfo.environment
        env["KUWAN_PORT"] = "\(port)"
        proc.environment = env
        proc.standardOutput = FileHandle.nullDevice
        proc.standardError = FileHandle.nullDevice
        try? proc.run()
        serverProcess = proc
    }

    func setupMenu() {
        let mainMenu = NSMenu()
        let appItem = NSMenuItem()
        mainMenu.addItem(appItem)
        let appMenu = NSMenu()
        appMenu.addItem(withTitle: "重新載入", action: #selector(reloadPage), keyEquivalent: "r")
        appMenu.addItem(withTitle: "切換全螢幕", action: #selector(toggleFullScreenMode), keyEquivalent: "f")
        appMenu.addItem(NSMenuItem.separator())
        appMenu.addItem(withTitle: "結束 酷玩 TV", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")
        appItem.submenu = appMenu

        let editItem = NSMenuItem()
        mainMenu.addItem(editItem)
        let editMenu = NSMenu(title: "編輯")
        editMenu.addItem(withTitle: "剪下", action: #selector(NSText.cut(_:)), keyEquivalent: "x")
        editMenu.addItem(withTitle: "拷貝", action: #selector(NSText.copy(_:)), keyEquivalent: "c")
        editMenu.addItem(withTitle: "貼上", action: #selector(NSText.paste(_:)), keyEquivalent: "v")
        editMenu.addItem(withTitle: "全選", action: #selector(NSText.selectAll(_:)), keyEquivalent: "a")
        editItem.submenu = editMenu

        NSApp.mainMenu = mainMenu
    }

    func setupWindow() {
        let screenRect = NSScreen.main?.visibleFrame ?? NSRect(x: 0, y: 0, width: 1280, height: 800)
        let w = min(1320, screenRect.width * 0.88)
        let h = min(820, screenRect.height * 0.88)
        let rect = NSRect(
            x: screenRect.midX - w / 2,
            y: screenRect.midY - h / 2,
            width: w,
            height: h
        )

        window = NSWindow(
            contentRect: rect,
            styleMask: [.titled, .closable, .miniaturizable, .resizable],
            backing: .buffered,
            defer: false
        )
        window.title = "酷玩 TV"
        window.titlebarAppearsTransparent = true
        window.backgroundColor = NSColor(red: 0.043, green: 0.063, blue: 0.133, alpha: 1.0)
        window.appearance = NSAppearance(named: .darkAqua)
        window.collectionBehavior = [.fullScreenPrimary]
        window.delegate = self

        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.userContentController.add(self, name: "kuwanLogin")
        config.userContentController.add(self, name: "kuwanApp")
        let ytBridgeJS = """
        (function(){
          if (window === window.top) return;
          if (location.hostname.indexOf('youtube') === -1) return;
          window.addEventListener('message', function(e){
            var d = e.data;
            if (!d || d.__kuwanYt !== true) return;
            var v = document.querySelector('video');
            if (d.action === 'toggle') {
              if (v) {
                if (v.paused) v.play().catch(function(){});
                else v.pause();
              } else {
                var btn = document.querySelector('.ytp-play-button');
                if (btn) btn.click();
              }
            } else if (d.action === 'seek' && v && isFinite(v.currentTime)) {
              v.currentTime = Math.max(0, v.currentTime + (d.delta || 0));
            } else if (d.action === 'click') {
              var t = document.elementFromPoint(d.x || 0, d.y || 0);
              var isCtrl = t && (t.closest('button, a, .ytp-chrome-bottom, .ytp-ad-skip-button, .ytp-skip-ad-button, .ytp-panel-menu, .ytp-progress-bar'));
              if (isCtrl) {
                isCtrl.click();
                if (t !== isCtrl) t.click();
              } else if (v) {
                if (v.paused) v.play().catch(function(){});
                else v.pause();
              } else if (t) {
                t.click();
              }
            }
          });
        })();
        """
        config.userContentController.addUserScript(
            WKUserScript(source: ytBridgeJS, injectionTime: .atDocumentStart, forMainFrameOnly: false)
        )
        config.mediaTypesRequiringUserActionForPlayback = []
        config.allowsAirPlayForMediaPlayback = true
        config.preferences.setValue(true, forKey: "allowFileAccessFromFileURLs")

        webView = WKWebView(frame: window.contentView!.bounds, configuration: config)
        webView.autoresizingMask = [.width, .height]
        webView.setValue(false, forKey: "drawsBackground")
        window.contentView?.addSubview(webView)
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    func waitAndLoad() {
        let url = URL(string: "http://127.0.0.1:\(port)/")!
        let checkUrl = URL(string: "http://127.0.0.1:\(port)/api/state")!
        DispatchQueue.global(qos: .userInitiated).async {
            for _ in 0..<40 {
                if let _ = try? Data(contentsOf: checkUrl) {
                    break
                }
                Thread.sleep(forTimeInterval: 0.1)
            }
            DispatchQueue.main.async {
                self.webView.load(URLRequest(url: url))
            }
        }
    }

    @objc func reloadPage() {
        webView.reload()
    }

    @objc func toggleFullScreenMode() {
        window.toggleFullScreen(nil)
    }

    func performNativeClick(x: CGFloat, yFromTop: CGFloat) {
        NSApp.activate(ignoringOtherApps: true)
        window.makeKeyAndOrderFront(nil)
        let h = webView.bounds.height
        let pt = NSPoint(x: x, y: max(1, h - yFromTop))
        let ts = ProcessInfo.processInfo.systemUptime
        if let move = NSEvent.mouseEvent(
            with: .mouseMoved, location: pt, modifierFlags: [],
            timestamp: ts, windowNumber: window.windowNumber,
            context: nil, eventNumber: 0, clickCount: 0, pressure: 0
        ) {
            window.sendEvent(move)
        }
        if let down = NSEvent.mouseEvent(
            with: .leftMouseDown, location: pt, modifierFlags: [],
            timestamp: ts + 0.01, windowNumber: window.windowNumber,
            context: nil, eventNumber: 1, clickCount: 1, pressure: 1.0
        ) {
            window.sendEvent(down)
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.04) {
            let ts2 = ProcessInfo.processInfo.systemUptime
            if let up = NSEvent.mouseEvent(
                with: .leftMouseUp, location: pt, modifierFlags: [],
                timestamp: ts2, windowNumber: self.window.windowNumber,
                context: nil, eventNumber: 1, clickCount: 1, pressure: 0.0
            ) {
                self.window.sendEvent(up)
            }
        }
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        if message.name == "kuwanLogin", let site = message.body as? String {
            openLoginWindow(site: site)
        } else if message.name == "kuwanApp" {
            if let action = message.body as? String {
                let isFull = window.styleMask.contains(.fullScreen)
                if action == "toggleFullScreen" {
                    NSApp.activate(ignoringOtherApps: true)
                    window.toggleFullScreen(nil)
                } else if action == "enterFullScreen", !isFull {
                    NSApp.activate(ignoringOtherApps: true)
                    window.toggleFullScreen(nil)
                } else if action == "exitFullScreen", isFull {
                    window.toggleFullScreen(nil)
                } else if action == "clickCenter" {
                    performNativeClick(x: webView.bounds.midX, yFromTop: webView.bounds.midY)
                }
            } else if let dict = message.body as? [String: Any],
                      let action = dict["action"] as? String, action == "click",
                      let x = dict["x"] as? Double, let y = dict["y"] as? Double {
                performNativeClick(x: CGFloat(x), yFromTop: CGFloat(y))
            }
        }
    }

    func openLoginWindow(site: String) {
        let isBili = (site == "bili")
        let targetUrl = isBili
            ? "https://passport.bilibili.com/login"
            : "https://accounts.google.com/ServiceLogin?service=youtube&continue=https://www.youtube.com/"
        let title = isBili ? "登入哔哩哔哩（登入後關閉此視窗自動同步）" : "登入 YouTube（登入後關閉此視窗即可生效）"

        let rect = NSRect(x: 0, y: 0, width: 960, height: 680)
        let lw = NSWindow(
            contentRect: rect,
            styleMask: [.titled, .closable, .resizable],
            backing: .buffered,
            defer: false
        )
        lw.title = title
        lw.center()
        lw.delegate = self

        let cfg = WKWebViewConfiguration()
        cfg.websiteDataStore = .default()
        let lv = WKWebView(frame: lw.contentView!.bounds, configuration: cfg)
        lv.autoresizingMask = [.width, .height]
        lv.customUserAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"
        lw.contentView?.addSubview(lv)
        lv.load(URLRequest(url: URL(string: targetUrl)!))
        lw.makeKeyAndOrderFront(nil)

        loginWindow = lw
        loginWebView = lv
    }

    func windowWillClose(_ notification: Notification) {
        guard let closing = notification.object as? NSWindow, closing == loginWindow else { return }
        syncBiliCookies()
        loginWindow = nil
        loginWebView = nil
    }

    func syncBiliCookies() {
        WKWebsiteDataStore.default().httpCookieStore.getAllCookies { cookies in
            let biliCookies = cookies.filter { $0.domain.contains("bilibili.com") }
            guard biliCookies.contains(where: { $0.name == "SESSDATA" }) else { return }
            let header = biliCookies.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
            var req = URLRequest(url: URL(string: "http://127.0.0.1:\(self.port)/api/bili/cookie")!)
            req.httpMethod = "POST"
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = try? JSONSerialization.data(withJSONObject: ["cookie": header])
            URLSession.shared.dataTask(with: req).resume()
        }
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        return true
    }

    func applicationWillTerminate(_ notification: Notification) {
        serverProcess?.terminate()
    }
}

let app = NSApplication.shared
let delegate = AppDelegate()
app.delegate = delegate
app.setActivationPolicy(.regular)
app.run()
