import CryptoKit
import DeviceCheck
import Foundation
import Security

actor AppAttestClient {
    enum AttestError: LocalizedError {
        case invalidResponse
        case serverRejected(String)

        var errorDescription: String? {
            switch self {
            case .invalidResponse:
                return "Could not verify app session. Please try again."
            case .serverRejected(let message):
                return message
            }
        }
    }

    private struct ChallengeResponse: Decodable {
        let challenge: String
    }

    private struct TokenResponse: Decodable {
        let token: String
        let expiresIn: Int
        let deviceId: String

        enum CodingKeys: String, CodingKey {
            case token
            case expiresIn = "expires_in"
            case deviceId = "device_id"
        }
    }

    private struct ServerErrorResponse: Decodable {
        let error: String?
    }

    private let baseURL: URL
    private let session: URLSession
    private let keychainService = "org.weisssolutions.swc.attest"
    private let keyIDAccount = "app_attest_key_id"
    private let devIDAccount = "dev_device_id"

    private var cachedToken: String?
    private var tokenExpiresAt: Date = .distantPast

    init(baseURL: URL = AppConfig.apiBaseURL, session: URLSession = .shared) {
        self.baseURL = baseURL
        self.session = session
    }

    func validBearerToken() async throws -> String {
        if let token = cachedToken, tokenExpiresAt.timeIntervalSinceNow > 60 {
            return token
        }
        let response = try await fetchFreshToken()
        cachedToken = response.token
        tokenExpiresAt = Date().addingTimeInterval(TimeInterval(response.expiresIn))
        return response.token
    }

    func invalidateCachedToken() {
        cachedToken = nil
        tokenExpiresAt = .distantPast
    }

    private func fetchFreshToken() async throws -> TokenResponse {
        let service = DCAppAttestService.shared
        guard service.isSupported else {
            return try await authenticateDevDevice()
        }

        if let existingKeyID = readKeychain(account: keyIDAccount) {
            do {
                return try await authenticateWithAssertion(service: service, keyID: existingKeyID)
            } catch {
                // Re-attest once if the server no longer recognizes this key.
                deleteKeychain(account: keyIDAccount)
            }
        }

        return try await registerNewAttestedKey(service: service)
    }

    private func registerNewAttestedKey(service: DCAppAttestService) async throws -> TokenResponse {
        let keyID = try await service.generateKey()
        let challenge = try await requestChallenge()
        let clientDataHash = Data(SHA256.hash(data: Data(challenge.utf8)))
        let attestation = try await service.attestKey(keyID, clientDataHash: clientDataHash)

        let body: [String: String] = [
            "key_id": keyID,
            "attestation": attestation.base64EncodedString(),
            "challenge": challenge
        ]

        let response: TokenResponse = try await postJSON(path: "v1/app/attest/register", body: body)
        writeKeychain(value: keyID, account: keyIDAccount)
        return response
    }

    private func authenticateWithAssertion(service: DCAppAttestService, keyID: String) async throws -> TokenResponse {
        let challenge = try await requestChallenge()
        let clientData = try JSONEncoder().encode(["challenge": challenge])
        let clientDataHash = Data(SHA256.hash(data: clientData))
        let assertion = try await service.generateAssertion(keyID, clientDataHash: clientDataHash)

        let body: [String: String] = [
            "key_id": keyID,
            "assertion": assertion.base64EncodedString(),
            "client_data": clientData.base64EncodedString()
        ]

        return try await postJSON(path: "v1/app/attest/token", body: body)
    }

    private func authenticateDevDevice() async throws -> TokenResponse {
        let devID: String
        if let saved = readKeychain(account: devIDAccount) ?? UserDefaults.standard.string(forKey: devIDAccount) {
            devID = saved
        } else {
            devID = UUID().uuidString.lowercased()
            writeKeychain(value: devID, account: devIDAccount)
            UserDefaults.standard.set(devID, forKey: devIDAccount)
        }

        let challenge = try await requestChallenge()
        let body: [String: String] = [
            "dev_device_id": devID,
            "challenge": challenge
        ]
        return try await postJSON(path: "v1/app/attest/register", body: body)
    }

    private func requestChallenge() async throws -> String {
        let response: ChallengeResponse = try await postJSON(path: "v1/app/attest/challenge", body: [String: String]())
        return response.challenge
    }

    private func postJSON<Body: Encodable, Response: Decodable>(path: String, body: Body) async throws -> Response {
        var request = URLRequest(url: baseURL.appending(path: path))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(AppConfig.appVersion, forHTTPHeaderField: "X-App-Version")
        request.setValue(AppConfig.platformName, forHTTPHeaderField: "X-App-Platform")
        request.httpBody = try JSONEncoder().encode(body)

        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw AttestError.invalidResponse
        }
        guard (200..<300).contains(http.statusCode) else {
            let serverMsg = (try? JSONDecoder().decode(ServerErrorResponse.self, from: data))?.error
            throw AttestError.serverRejected(serverMsg ?? "Authentication failed.")
        }
        return try JSONDecoder().decode(Response.self, from: data)
    }

    private func readKeychain(account: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data,
              let value = String(data: data, encoding: .utf8),
              !value.isEmpty else {
            return nil
        }
        return value
    }

    private func writeKeychain(value: String, account: String) {
        let data = Data(value.utf8)
        deleteKeychain(account: account)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: account,
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        ]
        SecItemAdd(query as CFDictionary, nil)
    }

    private func deleteKeychain(account: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: keychainService,
            kSecAttrAccount as String: account
        ]
        SecItemDelete(query as CFDictionary)
    }
}
