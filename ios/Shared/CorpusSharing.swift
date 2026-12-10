import Foundation
import OpenChatModels
import OpenChatUI

/// Share links hosted by the Standard Works Corpus API. A chat's link shows its messages and
/// artifacts up to the moment it was shared, and an artifact's link always shows what was last shared.
struct CorpusSharing: OpenChatSharingProvider {
    let attestClient: AppAttestClient

    func currentAccess(for conversationID: UUID) async -> OpenChatShareAccess {
        guard let response = try? await send("GET", "chats/\(conversationID.uuidString)") else { return .onlyMe }
        return response.access
    }

    func setAccess(_ access: OpenChatShareAccess, for conversation: ChatConversation) async throws -> URL? {
        let path = "chats/\(conversation.id.uuidString)"
        switch access {
        case .onlyMe:
            _ = try await send("DELETE", path)
            return nil
        case .anyoneWithLink:
            let body = SharedChat(title: conversation.title, items: conversation.items.compactMap(SharedItem.init))
            return try await send("PUT", path, body: body).url
        }
    }

    func shareLink(for artifact: ArtifactItem, conversationID: UUID) async throws -> URL {
        guard let item = SharedItem(artifact: artifact) else { throw SharingError("This artifact can't be shared as a link.") }
        guard let url = try await send("PUT", "artifacts/\(Self.pathID(artifact.id))", body: item).url else {
            throw SharingError("Couldn't create a link.")
        }
        return url
    }

    private func send(_ method: String, _ path: String, body: (some Encodable)? = Optional<SharedChat>.none) async throws -> ShareResponse {
        var request = URLRequest(url: AppConfig.chatBaseURL.appending(path: "shares/\(path)"))
        request.httpMethod = method
        request.setValue("Bearer \(try await attestClient.validBearerToken())", forHTTPHeaderField: "Authorization")
        request.setValue(AppConfig.appVersion, forHTTPHeaderField: "X-App-Version")
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONEncoder().encode(body)
        }
        let (data, response) = try await URLSession.shared.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        if status == 401 { await attestClient.invalidateCachedToken() }
        guard (200..<300).contains(status) else {
            let message = (try? JSONDecoder().decode(ShareFailure.self, from: data))?.error.message
            throw SharingError(message ?? "Couldn't update the link. Try again.")
        }
        return try JSONDecoder().decode(ShareResponse.self, from: data)
    }

    /// Artifact ids become part of the link's path, which the server limits to letters, digits, and `._:-`.
    private static func pathID(_ id: String) -> String {
        let allowed = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._:-")
        return String(id.map { allowed.contains($0) ? $0 : "-" }.prefix(128))
    }
}

struct SharingError: LocalizedError {
    let message: String
    init(_ message: String) { self.message = message }
    var errorDescription: String? { message }
}

private struct SharedChat: Encodable {
    let title: String
    let items: [SharedItem]
}

private struct SharedItem: Encodable {
    let type: String
    var role: String?
    var text: String?
    var title: String?
    var mimeType: String?
    var content: String?

    enum CodingKeys: String, CodingKey {
        case type, role, text, title, content
        case mimeType = "mime_type"
    }

    init?(_ item: ChatItem) {
        switch item {
        case .message(let message) where message.role == .user || message.role == .assistant:
            let text = message.text.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !text.isEmpty else { return nil }
            self.init(type: "message", role: message.role.rawValue, text: text)
        case .artifact(let artifact):
            self.init(artifact: artifact)
        default:
            return nil
        }
    }

    init?(artifact: ArtifactItem) {
        guard artifact.kind != .inlineWidget, case .inline(let content) = artifact.storage else { return nil }
        self.init(type: "artifact", title: artifact.title, mimeType: artifact.mimeType, content: content)
    }

    private init(type: String, role: String? = nil, text: String? = nil, title: String? = nil, mimeType: String? = nil, content: String? = nil) {
        self.type = type
        self.role = role
        self.text = text
        self.title = title
        self.mimeType = mimeType
        self.content = content
    }
}

private struct ShareResponse: Decodable {
    let access: OpenChatShareAccess
    let url: URL?

    enum CodingKeys: String, CodingKey { case access, url }

    init(from decoder: any Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        access = try container.decode(String.self, forKey: .access) == "anyone_with_link" ? .anyoneWithLink : .onlyMe
        url = try container.decodeIfPresent(URL.self, forKey: .url)
    }
}

private struct ShareFailure: Decodable {
    struct Detail: Decodable { let message: String }
    let error: Detail
}
