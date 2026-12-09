import Foundation
import OpenChatModels
import OpenChatTransports

/// Adds app version/platform headers, intercepts HTTP 426 update gates, and triggers usage refresh after replies.
struct ProxyHTTPClient: HTTPClient {
    private let base: URLSessionHTTPClient
    private let onUpgradeRequired: @Sendable (String?, URL?) async -> Void
    private let onChatCompleted: @Sendable () async -> Void
    private let onUnauthorized: @Sendable () async -> Void

    init(
        session: URLSession = .shared,
        onUpgradeRequired: @escaping @Sendable (String?, URL?) async -> Void,
        onChatCompleted: @escaping @Sendable () async -> Void,
        onUnauthorized: @escaping @Sendable () async -> Void
    ) {
        self.base = URLSessionHTTPClient(session: session)
        self.onUpgradeRequired = onUpgradeRequired
        self.onChatCompleted = onChatCompleted
        self.onUnauthorized = onUnauthorized
    }

    func data(for request: URLRequest) async throws -> (HTTPResponseHead, Data) {
        let decorated = decorate(request)
        let (head, body) = try await base.data(for: decorated)
        await handleStatus(head.statusCode, bodyData: body)
        return (head, body)
    }

    func stream(for request: URLRequest) async throws -> (HTTPResponseHead, AsyncThrowingStream<Data, any Error>) {
        let decorated = decorate(request)
        let (head, stream) = try await base.stream(for: decorated)

        if head.statusCode == 426 {
            var collected = Data()
            for try await chunk in stream {
                collected.append(chunk)
                if collected.count > 8_192 { break }
            }
            await handleStatus(426, bodyData: collected)
            let replay = AsyncThrowingStream<Data, any Error> { continuation in
                continuation.yield(collected)
                continuation.finish()
            }
            return (head, replay)
        }

        if head.statusCode == 401 {
            await onUnauthorized()
            return (head, stream)
        }

        if head.isSuccess {
            let notify = onChatCompleted
            let wrapped = AsyncThrowingStream<Data, any Error> { continuation in
                let task = Task {
                    do {
                        for try await chunk in stream {
                            continuation.yield(chunk)
                        }
                        continuation.finish()
                        await notify()
                    } catch {
                        continuation.finish(throwing: error)
                        await notify()
                    }
                }
                continuation.onTermination = { _ in task.cancel() }
            }
            return (head, wrapped)
        }

        return (head, stream)
    }

    private func decorate(_ request: URLRequest) -> URLRequest {
        var copy = request
        copy.setValue(AppConfig.appVersion, forHTTPHeaderField: "X-App-Version")
        copy.setValue(AppConfig.platformName, forHTTPHeaderField: "X-App-Platform")
        return copy
    }

    private func handleStatus(_ statusCode: Int, bodyData: Data) async {
        if statusCode == 426 {
            let parsed = try? JSONDecoder().decode(UpgradeEnvelope.self, from: bodyData)
            let url = parsed?.error.updateUrl.flatMap(URL.init(string:))
            await onUpgradeRequired(parsed?.error.message, url)
        } else if statusCode == 401 {
            await onUnauthorized()
        }
    }

    private struct UpgradeEnvelope: Decodable {
        struct ErrorBody: Decodable {
            let message: String?
            let updateUrl: String?

            enum CodingKeys: String, CodingKey {
                case message
                case updateUrl = "update_url"
            }
        }
        let error: ErrorBody
    }
}
