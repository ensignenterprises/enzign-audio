import Foundation

/** Thrown when a home server's certificate does not match its pairing. */
public struct CertificateRejected: Error, Equatable {
    public let reason: String
}

/**
 * The parts of an X.509 certificate that a pinned home connection checks:
 * the DER SubjectPublicKeyInfo the pin hashes, the validity period and the
 * IP addresses in its subject alternative names. Only DER is accepted.
 */
public struct ServerCertificate: Equatable {
    public let subjectPublicKeyInfo: Data
    public let notBefore: Date
    public let notAfter: Date
    public let ipAddresses: [[UInt8]]

    public init(der: Data) throws {
        var reader = DERReader(der)
        var certificate = try reader.sequence()
        var tbs = try certificate.sequence()
        if tbs.peekTag == 0xA0 { _ = try tbs.element() } // [0] version
        _ = try tbs.element(tag: 0x02) // serial number
        _ = try tbs.element(tag: 0x30) // signature algorithm
        _ = try tbs.element(tag: 0x30) // issuer
        var validity = try tbs.sequence()
        notBefore = try validity.time()
        notAfter = try validity.time()
        _ = try tbs.element(tag: 0x30) // subject
        subjectPublicKeyInfo = try tbs.element(tag: 0x30).encoded
        var addresses: [[UInt8]] = []
        while !tbs.isAtEnd {
            let field = try tbs.element()
            guard field.tag == 0xA3 else { continue } // [3] extensions
            var extensionsField = DERReader(field.content)
            var extensions = try extensionsField.sequence()
            while !extensions.isAtEnd {
                var ext = try extensions.sequence()
                let oid = try ext.element(tag: 0x06).content
                if ext.peekTag == 0x01 { _ = try ext.element() } // critical
                let value = try ext.element(tag: 0x04).content
                guard oid == Data([0x55, 0x1D, 0x11]) else { continue } // subjectAltName
                var namesField = DERReader(value)
                var names = try namesField.sequence()
                while !names.isAtEnd {
                    let name = try names.element()
                    if name.tag == 0x87 { addresses.append([UInt8](name.content)) } // iPAddress
                }
            }
        }
        ipAddresses = addresses
    }

    /**
     * Checks that this leaf matches [server]: its key hashes to the pin, it is
     * valid at [now] and it names the server's IP address. [sha256] is the
     * platform's hash, so this file needs no crypto library.
     */
    public func check(
        against server: PinnedServer,
        now: Date,
        sha256: (Data) -> [UInt8]
    ) throws {
        guard constantTimeEqual(sha256(subjectPublicKeyInfo), server.pinDigest) else {
            throw CertificateRejected(reason: "pin mismatch")
        }
        guard notBefore <= now, now <= notAfter else { throw CertificateRejected(reason: "expired or not yet valid") }
        guard let address = ipAddressBytes(server.host), ipAddresses.contains(address) else {
            throw CertificateRejected(reason: "address mismatch")
        }
    }
}

func constantTimeEqual(_ lhs: [UInt8], _ rhs: [UInt8]) -> Bool {
    guard lhs.count == rhs.count else { return false }
    var difference: UInt8 = 0
    for index in lhs.indices { difference |= lhs[index] ^ rhs[index] }
    return difference == 0
}

/** The network-order bytes of an IPv4 or IPv6 literal, or nil. */
func ipAddressBytes(_ host: String) -> [UInt8]? {
    if isIPv4(host) { return host.split(separator: ".").map { UInt8($0)! } }
    guard host.contains(":"), !host.contains("%") else { return nil }
    let halves = host.components(separatedBy: "::")
    guard halves.count <= 2 else { return nil }
    func groups(_ part: String) -> [UInt16]? {
        if part.isEmpty { return [] }
        var result: [UInt16] = []
        for group in part.split(separator: ":", omittingEmptySubsequences: false) {
            guard (1...4).contains(group.count), let value = UInt16(group, radix: 16) else { return nil }
            result.append(value)
        }
        return result
    }
    guard let head = groups(halves[0]) else { return nil }
    var words = head
    if halves.count == 2 {
        guard let tail = groups(halves[1]), head.count + tail.count < 8 else { return nil }
        words += Array(repeating: 0, count: 8 - head.count - tail.count) + tail
    }
    guard words.count == 8 else { return nil }
    return words.flatMap { [UInt8($0 >> 8), UInt8($0 & 0xFF)] }
}

private struct DERElement {
    let tag: UInt8
    let content: Data
    let encoded: Data
}

/** A minimal DER reader: definite lengths only, as DER requires. */
private struct DERReader {
    private let data: Data
    private var offset: Int

    init(_ data: Data) {
        self.data = Data(data)
        offset = 0
    }

    var isAtEnd: Bool { offset >= data.count }
    var peekTag: UInt8? { isAtEnd ? nil : data[offset] }

    mutating func element(tag expected: UInt8? = nil) throws -> DERElement {
        let start = offset
        guard offset + 2 <= data.count else { throw CertificateRejected(reason: "truncated certificate") }
        let tag = data[offset]
        if let expected, tag != expected { throw CertificateRejected(reason: "unexpected certificate field") }
        var length = Int(data[offset + 1])
        offset += 2
        if length & 0x80 != 0 {
            let count = length & 0x7F
            guard (1...4).contains(count), offset + count <= data.count else {
                throw CertificateRejected(reason: "bad certificate length")
            }
            length = 0
            for _ in 0..<count {
                length = length << 8 | Int(data[offset])
                offset += 1
            }
        }
        guard length <= data.count - offset else { throw CertificateRejected(reason: "truncated certificate") }
        let content = data.subdata(in: offset..<offset + length)
        offset += length
        return DERElement(tag: tag, content: content, encoded: data.subdata(in: start..<offset))
    }

    mutating func sequence() throws -> DERReader {
        DERReader(try element(tag: 0x30).content)
    }

    mutating func time() throws -> Date {
        let field = try element()
        guard let text = String(data: field.content, encoding: .ascii), text.hasSuffix("Z") else {
            throw CertificateRejected(reason: "bad certificate time")
        }
        let digits = String(text.dropLast())
        let full: String
        switch field.tag {
        case 0x17 where digits.count == 12: // UTCTime YYMMDDHHMMSS
            let year = Int(digits.prefix(2)) ?? 0
            full = (year >= 50 ? "19" : "20") + digits
        case 0x18 where digits.count == 14: // GeneralizedTime YYYYMMDDHHMMSS
            full = digits
        default:
            throw CertificateRejected(reason: "bad certificate time")
        }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = TimeZone(identifier: "UTC")
        formatter.dateFormat = "yyyyMMddHHmmss"
        guard full.allSatisfy(\.isASCII), let date = formatter.date(from: full) else {
            throw CertificateRejected(reason: "bad certificate time")
        }
        return date
    }
}
