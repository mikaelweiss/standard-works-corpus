import Foundation
import Observation

struct DailyUsage: Sendable, Equatable {
    let usedUSD: Double
    let limitUSD: Double
    let remainingUSD: Double
    let percentUsed: Double
    let requestCount: Int
    let resetsAt: Date?

    var progressFraction: Double {
        guard limitUSD > 0 else { return 0 }
        return min(max(usedUSD / limitUSD, 0), 1)
    }
}

@MainActor
@Observable
final class AppGateState {
    var updateRequired = false
    var updateMessage = "Please update Standard Works Corpus to continue studying."
    var updateURL: URL?
    var usage: DailyUsage?
    var isLoadingUsage = false
    var usageError: String?

    private let baseURL: URL
    private let session: URLSession

    init(baseURL: URL = AppConfig.apiBaseURL, session: URLSession = .shared) {
        self.baseURL = baseURL
        self.session = session
    }

    func refreshConfig() async {
        var request = URLRequest(url: baseURL.appending(path: "v1/app/config"))
        request.setValue(AppConfig.appVersion, forHTTPHeaderField: "X-App-Version")
        request.setValue(AppConfig.platformName, forHTTPHeaderField: "X-App-Platform")

        do {
            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
                return
            }
            let payload = try JSONDecoder().decode(ConfigPayload.self, from: data)
            updateRequired = payload.updateRequired
            if let message = payload.updateMessage, !message.isEmpty {
                updateMessage = message
            }
            if let urlStr = payload.updateUrl {
                updateURL = URL(string: urlStr)
            }
        } catch {
            // Leave the app usable if the config check fails while offline.
        }
    }

    func handleUpgradeRequired(message: String?, url: URL?) {
        updateRequired = true
        if let message, !message.isEmpty {
            updateMessage = message
        }
        if let url {
            updateURL = url
        }
    }

    func refreshUsage(attestClient: AppAttestClient) async {
        isLoadingUsage = true
        usageError = nil
        defer { isLoadingUsage = false }

        do {
            let token = try await attestClient.validBearerToken()
            var request = URLRequest(url: baseURL.appending(path: "v1/app/usage"))
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
            request.setValue(AppConfig.appVersion, forHTTPHeaderField: "X-App-Version")
            request.setValue(AppConfig.platformName, forHTTPHeaderField: "X-App-Platform")

            let (data, response) = try await session.data(for: request)
            guard let http = response as? HTTPURLResponse else {
                usageError = "Unable to check usage right now."
                return
            }
            if http.statusCode == 401 {
                await attestClient.invalidateCachedToken()
                usageError = "Session refreshed. Pull to check usage again."
                return
            }
            guard (200..<300).contains(http.statusCode) else {
                usageError = "Unable to check usage right now."
                return
            }
            let decoded = try JSONDecoder().decode(UsagePayload.self, from: data)
            let isoFormatter = ISO8601DateFormatter()
            usage = DailyUsage(
                usedUSD: decoded.usedUsd,
                limitUSD: decoded.limitUsd,
                remainingUSD: decoded.remainingUsd,
                percentUsed: decoded.percentUsed,
                requestCount: decoded.requestCount,
                resetsAt: decoded.resetsAt.flatMap { isoFormatter.date(from: $0) }
            )
        } catch {
            usageError = "Connect to the internet to check your daily allowance."
        }
    }

    private struct ConfigPayload: Decodable {
        let updateRequired: Bool
        let updateMessage: String?
        let updateUrl: String?

        enum CodingKeys: String, CodingKey {
            case updateRequired = "update_required"
            case updateMessage = "update_message"
            case updateUrl = "update_url"
        }
    }

    private struct UsagePayload: Decodable {
        let usedUsd: Double
        let limitUsd: Double
        let remainingUsd: Double
        let percentUsed: Double
        let requestCount: Int
        let resetsAt: String?

        enum CodingKeys: String, CodingKey {
            case usedUsd = "used_usd"
            case limitUsd = "limit_usd"
            case remainingUsd = "remaining_usd"
            case percentUsed = "percent_used"
            case requestCount = "request_count"
            case resetsAt = "resets_at"
        }
    }
}
