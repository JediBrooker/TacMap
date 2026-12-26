import Foundation
import CoreLocation

/// Current conditions for a coordinate, pulled from Open-Meteo (same as
/// elevation lookups, no API key needed). Units: °C, m/s, metres.
struct WeatherReading: Equatable {
    let temperatureC: Double?
    let windSpeedMs: Double?
    let windGustsMs: Double?
    let visibilityM: Double?
    let weatherCode: Int?
    var observedAt: Date? = nil
}

/// UAV flight risk from a WeatherReading vs configurable thresholds.
/// Takes the worst-of component risk, so one bad factor (e.g. high gusts)
/// flags the whole thing.
enum UAVRisk: Int, Comparable {
    case insufficient = -1, safe = 0, caution = 1, danger = 2
    static func < (l: UAVRisk, r: UAVRisk) -> Bool { l.rawValue < r.rawValue }

    var label: String {
        switch self {
        case .insufficient: return Messages.weatherInsufficient()
        case .safe:    return Messages.weatherWithinLimits()
        case .caution: return L10n.text("Marginal — caution")
        case .danger:  return L10n.text("Do not fly")
        }
    }
}

/// Default thresholds for small/consumer drones. Prob make these configurable later.
struct UAVThresholds {
    var windCautionMs = 7.0,  windDangerMs = 10.0
    var gustCautionMs = 8.0,  gustDangerMs = 12.0
    var visCautionM   = 5000.0, visDangerM = 1500.0
    var tempLowDangerC = -10.0, tempLowCautionC = 0.0
    var tempHighCautionC = 40.0, tempHighDangerC = 45.0
    static let `default` = UAVThresholds()
}

enum UAVAssessment {
    // Open-Meteo current values are quarter-hourly. Allow two periods of age
    // and a small clock skew. Known hazards still win over missing values.
    static func risk(for r: WeatherReading, _ t: UAVThresholds = .default, now: Date = Date()) -> UAVRisk {
        var level: UAVRisk = .safe
        func bump(_ x: UAVRisk) { if x > level { level = x } }

        if let w = r.windSpeedMs {
            if w >= t.windDangerMs { bump(.danger) } else if w >= t.windCautionMs { bump(.caution) }
        }
        if let g = r.windGustsMs {
            if g >= t.gustDangerMs { bump(.danger) } else if g >= t.gustCautionMs { bump(.caution) }
        }
        if let v = r.visibilityM {
            if v <= t.visDangerM { bump(.danger) } else if v <= t.visCautionM { bump(.caution) }
        }
        if let temp = r.temperatureC {
            if temp <= t.tempLowDangerC || temp >= t.tempHighDangerC { bump(.danger) }
            else if temp <= t.tempLowCautionC || temp >= t.tempHighCautionC { bump(.caution) }
        }
        // WMO codes used by Open-Meteo. Freezing precipitation, severe showers
        // and thunderstorms are always hazards, even with light surface wind.
        switch r.weatherCode {
        case 48, 56, 57, 65, 66, 67, 75, 82, 86, 95, 96, 97, 99: return .danger
        case 45, 51, 53, 55, 61, 63, 71, 73, 77, 80, 81, 85: bump(.caution)
        case 0, 1, 2, 3: break
        default: return level == .danger ? .danger : .insufficient
        }
        if level == .danger { return .danger }
        guard let observed = r.observedAt, (-120...1800).contains(now.timeIntervalSince(observed)),
              let wind = r.windSpeedMs, wind.isFinite, wind >= 0,
              let gusts = r.windGustsMs, gusts.isFinite, gusts >= 0,
              let visibility = r.visibilityM, visibility.isFinite, visibility >= 0,
              r.temperatureC?.isFinite == true else { return .insufficient }
        return level
    }
}

/// Fetch current conditions from Open-Meteo forecast endpoint.
actor WeatherService {

    private struct Response: Decodable {
        struct Current: Decodable {
            let time: TimeInterval?
            let visibility: Double?
            let temperature_2m: Double?
            let wind_speed_10m: Double?
            let wind_gusts_10m: Double?
            let weather_code: Int?
        }
        let current: Current?
    }

    func reading(for coordinate: CLLocationCoordinate2D) async -> WeatherReading? {
        // OPSEC: this sends the coordinate to Open-Meteo, so bail out
        // unless user opted into online lookups.
        guard OpsecSettings.shared.onlineLookups else { return nil }
        if coordinate.latitude == 0 && coordinate.longitude == 0 { return nil }
        // Coarsen to ~110 m (3 dp) so the exact position isn't disclosed.
        let coordinate = CLLocationCoordinate2D(
            latitude: (coordinate.latitude * 1000).rounded() / 1000,
            longitude: (coordinate.longitude * 1000).rounded() / 1000)

        var components = URLComponents(string: "https://api.open-meteo.com/v1/forecast")
        components?.queryItems = [
            URLQueryItem(name: "latitude",  value: String(coordinate.latitude)),
            URLQueryItem(name: "longitude", value: String(coordinate.longitude)),
            URLQueryItem(name: "current",   value: "temperature_2m,wind_speed_10m,wind_gusts_10m,weather_code,visibility"),
            URLQueryItem(name: "timeformat", value: "unixtime"),
            URLQueryItem(name: "wind_speed_unit", value: "ms"),
            URLQueryItem(name: "forecast_days", value: "1")
        ]
        guard let url = components?.url else { return nil }

        var request = URLRequest(url: url)
        request.timeoutInterval = 8
        do {
            request.cachePolicy = .reloadIgnoringLocalAndRemoteCacheData
            let (data, response) = try await NetworkSession.data(for: request, maximumBytes: 256 * 1024)
            guard OpsecSettings.shared.onlineLookups, !Task.isCancelled,
                  let http = response as? HTTPURLResponse,
                  (200...299).contains(http.statusCode) else { return nil }
            return try Self.decode(data)
        } catch {
            return nil
        }
    }

    static func decode(_ data: Data) throws -> WeatherReading? {
        let decoded = try JSONDecoder().decode(Response.self, from: data)
        guard let c = decoded.current else { return nil }
        return WeatherReading(
            temperatureC: c.temperature_2m,
            windSpeedMs: c.wind_speed_10m,
            windGustsMs: c.wind_gusts_10m,
            visibilityM: c.visibility,
            weatherCode: c.weather_code,
            observedAt: c.time.map { Date(timeIntervalSince1970: $0) }
        )
    }
}
