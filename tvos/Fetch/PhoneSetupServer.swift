import Foundation
import Network
import Security

// The phone setup page (#1631), as the Android TV's phone pages: a small HTTP server on the local
// network that a phone opens by QR code, to add or remove the open profile's addons and to back
// up or restore this Apple TV. The backup is the Android TV's file (FetchKit.exportBackup), so one
// made on either restores on the other. Access works as the Android TV's PairingGuard
// (docs/architecture/phone-config-security.md): local network only, and the QR code's one-time
// token buys the first phone that opens it a session cookie.

/// One request from a phone, read whole.
struct PhoneRequest {
    let method: String
    /// The path, without the query.
    let path: String
    let query: [String: String]
    /// By lowercased name.
    let headers: [String: String]
    let body: Data
    let remote: NWEndpoint.Host?
}

struct PhoneResponse {
    var status: Int
    var contentType: String
    var body: Data
    var headers: [(String, String)] = [("Cache-Control", "no-store")]

    static func json(_ object: Any, status: Int = 200) -> PhoneResponse {
        let data = (try? JSONSerialization.data(withJSONObject: object)) ?? Data("{}".utf8)
        return PhoneResponse(status: status, contentType: "application/json; charset=utf-8", body: data)
    }

    static func ok(_ message: String? = nil) -> PhoneResponse {
        var body = ["status": "ok"]
        if let message { body["message"] = message }
        return json(body)
    }

    static func error(_ message: String, status: Int = 400) -> PhoneResponse { json(["error": message], status: status) }

    static func text(_ message: String, status: Int) -> PhoneResponse {
        PhoneResponse(status: status, contentType: "text/plain; charset=utf-8", body: Data(message.utf8))
    }

    static func html(_ page: String) -> PhoneResponse {
        PhoneResponse(
            status: 200,
            contentType: "text/html; charset=utf-8",
            body: Data(page.utf8),
            headers: [("Cache-Control", "no-store"), ("X-Frame-Options", "DENY")]
        )
    }

    static func reason(_ status: Int) -> String {
        switch status {
        case 200: return "OK"
        case 303: return "See Other"
        case 400: return "Bad Request"
        case 401: return "Unauthorized"
        case 403: return "Forbidden"
        case 404: return "Not Found"
        case 413: return "Payload Too Large"
        default: return "Error"
        }
    }

    func encoded() -> Data {
        var head = "HTTP/1.1 \(status) \(Self.reason(status))\r\n"
        head += "Content-Type: \(contentType)\r\n"
        head += "Content-Length: \(body.count)\r\n"
        head += "Connection: close\r\n"
        for (name, value) in headers { head += "\(name): \(value)\r\n" }
        head += "\r\n"
        var data = Data(head.utf8)
        data.append(body)
        return data
    }
}

/// Who may use the phone setup page, as the Android TV's PairingGuard.
struct PhoneSetupGuard {
    enum Decision: Equatable {
        case allow
        /// The QR code's token: set the cookie and send the phone on to [location] without it.
        case paired(cookie: String, location: String)
        case deny(status: Int, message: String)
    }

    static let pairParam = "pair"
    static let cookieName = "fetch_pair"
    private static let maxSessions = 4

    /// The token in the QR code; nil once a phone has paired.
    private(set) var token: String? = PhoneSetupGuard.newSecret()
    private var sessions: Set<String> = []

    var pairedCount: Int { sessions.count }

    func pairingURL(host: String, port: UInt16) -> String {
        if let token { return "http://\(host):\(port)/?\(Self.pairParam)=\(token)" }
        return "http://\(host):\(port)/"
    }

    mutating func decide(remote: NWEndpoint.Host?, path: String, pairParam: String?, cookieHeader: String?) -> Decision {
        guard Self.isLocalNetwork(remote) else {
            return .deny(status: 403, message: "Only devices on your local network can open this page.")
        }
        if let session = Self.cookie(cookieHeader, named: Self.cookieName), sessions.contains(session) {
            return .allow
        }
        if let pairParam {
            if let expected = token, Self.constantTimeEquals(pairParam, expected) {
                token = nil
                let session = Self.newSecret()
                if sessions.count >= Self.maxSessions { sessions.removeAll() }
                sessions.insert(session)
                return .paired(
                    cookie: "\(Self.cookieName)=\(session); Path=/; HttpOnly; SameSite=Strict",
                    location: Self.safeRedirectPath(path)
                )
            }
            return .deny(status: 403, message: "This code was already used or has expired. Reopen the page on your TV to get a new code.")
        }
        return .deny(status: 401, message: "Scan the QR code on your TV to open this page.")
    }

    static func cookie(_ header: String?, named name: String) -> String? {
        guard let header else { return nil }
        for part in header.split(separator: ";") {
            let pair = part.trimmingCharacters(in: .whitespaces)
            if pair.hasPrefix(name + "=") {
                let value = String(pair.dropFirst(name.count + 1))
                return value.isEmpty ? nil : value
            }
        }
        return nil
    }

    /// Loopback, link-local and private addresses (RFC 1918, IPv6 unique local, carrier-grade NAT).
    static func isLocalNetwork(_ host: NWEndpoint.Host?) -> Bool {
        switch host {
        case .ipv4(let address)?:
            return isLocal(ipv4: [UInt8](address.rawValue))
        case .ipv6(let address)?:
            let bytes = [UInt8](address.rawValue)
            guard bytes.count == 16 else { return false }
            if bytes[0..<15].allSatisfy({ $0 == 0 }) && bytes[15] == 1 { return true }
            // An IPv4 address written as IPv6 (::ffff:a.b.c.d).
            if bytes[0..<10].allSatisfy({ $0 == 0 }) && bytes[10] == 0xFF && bytes[11] == 0xFF {
                return isLocal(ipv4: Array(bytes[12..<16]))
            }
            if bytes[0] == 0xFE && (bytes[1] & 0xC0) == 0x80 { return true }
            return (bytes[0] & 0xFE) == 0xFC
        default:
            return false
        }
    }

    static func isLocal(ipv4 bytes: [UInt8]) -> Bool {
        guard bytes.count == 4 else { return false }
        return bytes[0] == 10 || bytes[0] == 127
            || (bytes[0] == 172 && (bytes[1] & 0xF0) == 16)
            || (bytes[0] == 192 && bytes[1] == 168)
            || (bytes[0] == 169 && bytes[1] == 254)
            || (bytes[0] == 100 && (bytes[1] & 0xC0) == 64)
    }

    /// Only a path on this server: `//host` and `/\host` lead browsers elsewhere.
    static func safeRedirectPath(_ path: String) -> String {
        let trimmed = path.trimmingCharacters(in: .whitespaces)
        guard trimmed.hasPrefix("/") else { return "/" }
        let rest = trimmed.dropFirst()
        if rest.hasPrefix("/") || rest.hasPrefix("\\") { return "/" }
        if trimmed.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }) { return "/" }
        return trimmed
    }

    private static func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let left = Array(a.utf8)
        let right = Array(b.utf8)
        guard left.count == right.count else { return false }
        var difference: UInt8 = 0
        for index in left.indices { difference |= left[index] ^ right[index] }
        return difference == 0
    }

    static func newSecret() -> String {
        var bytes = [UInt8](repeating: 0, count: 16)
        if SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) != errSecSuccess {
            var generator = SystemRandomNumberGenerator()
            for index in bytes.indices { bytes[index] = UInt8.random(in: .min ... .max, using: &generator) }
        }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }
}

/// The phone setup page's server, while its screen is open.
@MainActor
final class PhoneSetupServer: ObservableObject {
    enum State: Equatable {
        case starting
        case running(url: String)
        /// No Wi-Fi or Ethernet address to put in the QR code.
        case noNetwork
        case failed
    }

    /// An addon link sent from the phone, waiting for OK on the TV. [replacing] is the addon
    /// being configured, which the link takes the place of.
    struct AddonProposal: Identifiable, Equatable {
        let id: String
        let url: String
        var replacing: String? = nil
    }

    /// An addon being configured (the Android TV's Configure): the page links to its own
    /// configuration page, and the link sent back replaces it.
    struct ConfigureTarget: Equatable {
        let addonId: String
        let name: String
        let configureUrl: String
    }

    private enum ProposalStatus {
        case pending
        case installed(name: String)
        case rejected
        case failed(String)
    }

    @Published private(set) var state: State = .starting
    @Published private(set) var pairedPhones = 0
    @Published private(set) var pendingAddon: AddonProposal?

    private static let firstPort: UInt16 = 8095
    private static let ports = 10
    /// A backup carries every profile's history.
    static let maxBody = 48 * 1024 * 1024
    private static let maxLinkLength = 8 * 1024

    private let store: AddonStore
    private var listener: NWListener?
    private var guardState = PhoneSetupGuard()
    private var port: UInt16 = PhoneSetupServer.firstPort
    private var proposals: [String: ProposalStatus] = [:]
    private var waiting: [AddonProposal] = []
    /// Phones are answered only between start and stop.
    private var isOpen = false
    /// An approved addon is installing; the next proposal waits for it.
    private var installing = false
    private let queue = DispatchQueue(label: "tv.fetch.phone-setup")

    /// Set while the server serves an addon's Configure screen rather than Configure from phone.
    let configuring: ConfigureTarget?

    init(store: AddonStore, configuring: ConfigureTarget? = nil) {
        self.store = store
        self.configuring = configuring
    }

    func start() {
        isOpen = true
        listen(on: Self.firstPort)
    }

    /// Closes the page: phones need a new code, and addons not yet answered aren't installed.
    func stop() {
        isOpen = false
        listener?.cancel()
        listener = nil
        for proposal in waiting + [pendingAddon].compactMap({ $0 }) {
            proposals[proposal.id] = .rejected
        }
        waiting = []
        pendingAddon = nil
    }

    private func listen(on port: UInt16) {
        guard let endpointPort = NWEndpoint.Port(rawValue: port),
              let listener = try? NWListener(using: .tcp, on: endpointPort) else {
            state = .failed
            return
        }
        self.port = port
        self.listener = listener
        let queue = self.queue
        listener.newConnectionHandler = { [weak self] connection in
            let remote: NWEndpoint.Host?
            if case .hostPort(let host, _) = connection.endpoint { remote = host } else { remote = nil }
            let phone = PhoneConnection(connection: connection, remote: remote) { request in
                guard let self else { return .text("Closed", status: 404) }
                return await self.handle(request)
            }
            phone.start(on: queue)
        }
        listener.stateUpdateHandler = { [weak self] newState in
            Task { @MainActor in self?.listenerChanged(newState, listener: listener, port: port) }
        }
        listener.start(queue: queue)
    }

    private func listenerChanged(_ newState: NWListener.State, listener: NWListener, port: UInt16) {
        guard listener === self.listener else { return }
        switch newState {
        case .ready:
            refreshAddress()
        case .failed:
            // The port is taken (another app's server): the next one.
            listener.cancel()
            if port < Self.firstPort + UInt16(Self.ports - 1) {
                listen(on: port + 1)
            } else {
                self.listener = nil
                state = .failed
            }
        default:
            break
        }
    }

    private func refreshAddress() {
        pairedPhones = guardState.pairedCount
        guard listener != nil else { return }
        if let host = Self.localAddress() {
            state = .running(url: guardState.pairingURL(host: host, port: port))
        } else {
            state = .noNetwork
        }
    }

    // MARK: - Requests

    private func handle(_ request: PhoneRequest) async -> PhoneResponse {
        // A connection accepted before the page closed is answered as the listener is: gone.
        guard isOpen else { return .text("Closed", status: 404) }
        let decision = guardState.decide(
            remote: request.remote,
            path: request.path,
            pairParam: request.query[PhoneSetupGuard.pairParam],
            cookieHeader: request.headers["cookie"]
        )
        switch decision {
        case .allow:
            break
        case .paired(let cookie, let location):
            refreshAddress()
            var response = PhoneResponse.text("", status: 303)
            response.headers += [("Set-Cookie", cookie), ("Location", location)]
            return response
        case .deny(let status, let message):
            return .text(message, status: status)
        }
        do {
            return try await route(request)
        } catch is CancellationError {
            return .error("Closed")
        } catch {
            return .error(error.localizedDescription)
        }
    }

    private func route(_ request: PhoneRequest) async throws -> PhoneResponse {
        switch (request.method, request.path) {
        case ("GET", "/"): return .html(PhoneSetupPage.html)
        case ("GET", "/api/addons"): return addonsList()
        case ("POST", "/api/addons"): return propose(request)
        case ("GET", "/api/addons/status"): return proposalStatus(request.query["id"])
        case ("POST", "/api/addons/remove"): return remove(request)
        case ("GET", "/api/backup/locked"): return lockedProfiles()
        case ("POST", "/api/backup"): return try await backup(request)
        case ("POST", "/api/backup/restore"): return try await restore(request)
        default: return .text("Not found", status: 404)
        }
    }

    private func addonsList() -> PhoneResponse {
        var body: [String: Any] = [
            "profile": store.currentProfile?.name ?? "",
            "installed": store.addons.map { ["id": $0.id, "name": $0.name] },
        ]
        if let blocked = store.kit.phoneChangesBlocked() { body["blocked"] = blocked }
        if let configuring {
            body["configure"] = ["name": configuring.name, "url": configuring.configureUrl]
        }
        return .json(body)
    }

    private func propose(_ request: PhoneRequest) -> PhoneResponse {
        if let blocked = store.kit.phoneChangesBlocked() { return .error(blocked, status: 403) }
        let raw = (Self.object(request.body)?["url"] as? String)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        guard !raw.isEmpty else { return .error("Paste an addon link first.") }
        guard raw.count <= Self.maxLinkLength else { return .error("That link is too long.") }
        guard let link = Self.addonLink(raw) else {
            return .error("That isn’t an addon link. It starts with https:// and usually ends in manifest.json.")
        }
        let proposal = AddonProposal(id: UUID().uuidString, url: link, replacing: configuring?.addonId)
        proposals[proposal.id] = .pending
        waiting.append(proposal)
        askNext()
        return .json(["status": "pending", "id": proposal.id])
    }

    /// The TV shows one addon at a time; the next waits for an answer.
    private func askNext() {
        guard isOpen, !installing, pendingAddon == nil, !waiting.isEmpty else { return }
        pendingAddon = waiting.removeFirst()
    }

    /// The answer on the TV to [pendingAddon].
    func answer(install: Bool) {
        guard let proposal = pendingAddon else { return }
        pendingAddon = nil
        guard install else {
            proposals[proposal.id] = .rejected
            // Once this alert has gone, the next one shows.
            Task {
                try? await Task.sleep(nanoseconds: 500_000_000)
                askNext()
            }
            return
        }
        // A profile with a PIN may have been opened while the alert was up.
        if let blocked = store.kit.phoneChangesBlocked() {
            proposals[proposal.id] = .failed(blocked)
            askNext()
            return
        }
        // One install at a time: the next alert waits for this one's outcome.
        installing = true
        Task {
            let outcome: AddonStore.InstallOutcome
            if let replacing = proposal.replacing {
                outcome = await store.replace(replacing, with: proposal.url)
            } else {
                outcome = await store.install(proposal.url)
            }
            switch outcome {
            case .installed(let addon): proposals[proposal.id] = .installed(name: addon.name)
            case .failed(let message): proposals[proposal.id] = .failed(message)
            case .cancelled: proposals[proposal.id] = .failed("Not installed. Send it again.")
            }
            installing = false
            askNext()
        }
    }

    private func proposalStatus(_ id: String?) -> PhoneResponse {
        guard let id, let status = proposals[id] else {
            return .json(["status": "failed", "message": "The TV no longer has this request. Send it again."])
        }
        switch status {
        case .pending: return .json(["status": "pending", "id": id])
        case .installed(let name): return .json(["status": "installed", "id": id, "name": name])
        case .rejected: return .json(["status": "rejected", "id": id, "message": "Not installed: it was declined on the Apple TV."])
        case .failed(let message): return .json(["status": "failed", "id": id, "message": message])
        }
    }

    private func remove(_ request: PhoneRequest) -> PhoneResponse {
        if let blocked = store.kit.phoneChangesBlocked() { return .error(blocked, status: 403) }
        guard let id = Self.object(request.body)?["id"] as? String,
              let addon = store.addons.first(where: { $0.id == id }) else {
            return .error("That addon isn’t on this profile any more.")
        }
        store.remove(addon)
        return .ok("Removed \(addon.name).")
    }

    private func lockedProfiles() -> PhoneResponse {
        .json(["profiles": store.kit.backupLockedProfiles().map { ["id": Int($0.slot), "name": $0.name, "main": $0.isMain] }])
    }

    private func backup(_ request: PhoneRequest) async throws -> PhoneResponse {
        let asked = String(data: request.body, encoding: .utf8) ?? "{}"
        let file = try await store.kit.saveBackup(request: asked)
        let day = ISO8601DateFormatter.string(from: Date(), timeZone: .current, formatOptions: [.withFullDate])
        var response = PhoneResponse(status: 200, contentType: "application/json; charset=utf-8", body: Data(file.json.utf8))
        response.headers.append(("Content-Disposition", "attachment; filename=\"fetch-backup-\(day).json\""))
        return response
    }

    private func restore(_ request: PhoneRequest) async throws -> PhoneResponse {
        guard let text = String(data: request.body, encoding: .utf8), !text.isEmpty else {
            return .error("Choose a backup file first.")
        }
        let summary = try await store.kit.loadBackup(text: text)
        if summary.changedOpenProfile { await store.restoredBackup() }
        return summary.ok ? .ok(summary.message) : .error(summary.message)
    }

    // MARK: - Helpers

    private static func object(_ data: Data) -> [String: Any]? {
        (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    /// What the phone pasted as an http(s) link: a `stremio://` link is its `https://` one.
    static func addonLink(_ raw: String) -> String? {
        var link = raw
        if link.lowercased().hasPrefix("stremio://") { link = "https://" + link.dropFirst("stremio://".count) }
        let lower = link.lowercased()
        guard lower.hasPrefix("https://") || lower.hasPrefix("http://"),
              let url = URL(string: link), url.host?.isEmpty == false else { return nil }
        return link
    }

    /// This Apple TV's IPv4 address on its network: Ethernet or Wi-Fi first.
    static func localAddress() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0, let first = list else { return nil }
        defer { freeifaddrs(list) }
        var other: String?
        for pointer in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let interface = pointer.pointee
            guard let address = interface.ifa_addr, address.pointee.sa_family == UInt8(AF_INET) else { continue }
            let flags = Int32(bitPattern: interface.ifa_flags)
            guard flags & IFF_UP != 0, flags & IFF_LOOPBACK == 0 else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else {
                continue
            }
            let ip = String(cString: host)
            if String(cString: interface.ifa_name).hasPrefix("en") { return ip }
            if other == nil { other = ip }
        }
        return other
    }
}

/// One phone's connection: a request read whole, answered, then closed.
private final class PhoneConnection {
    private let connection: NWConnection
    private let remote: NWEndpoint.Host?
    private let respond: (PhoneRequest) async -> PhoneResponse
    private var buffer = Data()

    /// The request line and headers can't be longer than this.
    private static let maxHead = 16 * 1024
    /// A phone that hasn't finished its request by then is let go.
    private static let timeoutSeconds = 120.0

    init(connection: NWConnection, remote: NWEndpoint.Host?, respond: @escaping (PhoneRequest) async -> PhoneResponse) {
        self.connection = connection
        self.remote = remote
        self.respond = respond
    }

    func start(on queue: DispatchQueue) {
        connection.start(queue: queue)
        queue.asyncAfter(deadline: .now() + Self.timeoutSeconds) { [connection] in connection.cancel() }
        receive()
    }

    private func receive() {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 256 * 1024) { data, _, isComplete, error in
            if let data { self.buffer.append(data) }
            if error != nil {
                self.connection.cancel()
                return
            }
            switch self.parse() {
            case .needMore:
                if isComplete { self.connection.cancel() } else { self.receive() }
            case .invalid(let response):
                self.send(response)
            case .request(let request):
                Task {
                    let response = await self.respond(request)
                    self.send(response)
                }
            }
        }
    }

    private func send(_ response: PhoneResponse) {
        connection.send(content: response.encoded(), completion: .contentProcessed { [connection] _ in connection.cancel() })
    }

    private enum Parsed {
        case needMore
        case invalid(PhoneResponse)
        case request(PhoneRequest)
    }

    private func parse() -> Parsed {
        guard let end = buffer.range(of: Data("\r\n\r\n".utf8)) else {
            return buffer.count > Self.maxHead ? .invalid(.text("Request too large", status: 413)) : .needMore
        }
        guard end.lowerBound - buffer.startIndex <= Self.maxHead else {
            return .invalid(.text("Request too large", status: 413))
        }
        guard let head = String(data: buffer.subdata(in: buffer.startIndex..<end.lowerBound), encoding: .utf8) else {
            return .invalid(.text("Bad request", status: 400))
        }
        var lines = head.components(separatedBy: "\r\n")
        let requestLine = lines.removeFirst().split(separator: " ")
        guard requestLine.count >= 2 else { return .invalid(.text("Bad request", status: 400)) }
        var headers: [String: String] = [:]
        for line in lines {
            guard let colon = line.firstIndex(of: ":") else { continue }
            let name = line[..<colon].trimmingCharacters(in: .whitespaces).lowercased()
            headers[name] = line[line.index(after: colon)...].trimmingCharacters(in: .whitespaces)
        }
        guard let length = Int(headers["content-length"] ?? "0"), length >= 0 else {
            return .invalid(.text("Bad request", status: 400))
        }
        guard length <= PhoneSetupServer.maxBody else {
            return .invalid(.error("That file is too large.", status: 413))
        }
        let bodyStart = end.upperBound
        guard buffer.endIndex - bodyStart >= length else { return .needMore }
        let body = buffer.subdata(in: bodyStart..<(bodyStart + length))
        let components = URLComponents(string: "http://tv" + String(requestLine[1]))
        var query: [String: String] = [:]
        components?.queryItems?.forEach { item in query[item.name] = item.value ?? "" }
        let path = components?.path ?? ""
        return .request(PhoneRequest(
            method: String(requestLine[0]).uppercased(),
            path: path.isEmpty ? "/" : path,
            query: query,
            headers: headers,
            body: body,
            remote: remote
        ))
    }
}
