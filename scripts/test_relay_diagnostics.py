"""Privacy checks for opt-in native relay tests using decrypted messages."""

import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


class RelayDiagnostics(unittest.TestCase):
    def test_mobile_interop_output_omits_private_values(self):
        # Keep test progress usable in CI. No peer/model dumps, raw observers,
        # arbitrary server errors, identifiers, or run-specific markers.
        ios = (ROOT / "ios/TacticalMapsTests/SyncNativeInteropTests.swift").read_text()
        android = (ROOT / "android/app/src/androidTest/java/com/tacmap/sync/"
                   "TacMapChatLiveInteropTest.kt").read_text()
        protocol = (ROOT / "ios/TacticalMapsTests/SyncProtocolV3Tests.swift").read_text()
        start = protocol.index("func testLiveProductionHandshakeWhenRelayIsProvided")
        handshake = protocol[start:protocol.index("\n    }", start)]
        for source in (ios, android, handshake):
            self.assertFalse("NativeInteropSocketObserver" in source)
            self.assertFalse("INTEROP_IOS_RAW" in source)
            for line in source.splitlines():
                if re.search(r"\b(print|println|XCTFail|AssertionError)\(", line):
                    self.assertNotRegex(line, r"\.body\b|\.keys\b|\.id\b|\.map\b|lastError|"
                                             r"runId|\\\(run\)|\.reason\b|\\\(error\)")
            # Equality/null assertions can print actual and expected values
            # automatically on failure. Compare sensitive values as booleans.
            for line in source.splitlines():
                if re.search(r"\b(?:XCTAssertEqual|assertEquals|assertNull)\(", line):
                    self.assertNotRegex(line, r"\.body\b|ActorId\b|\.name\b|relay\.trim|failureCode")
