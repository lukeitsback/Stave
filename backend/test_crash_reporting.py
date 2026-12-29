import time
import unittest
from fastapi.testclient import TestClient
import main

class CrashReportingTest(unittest.TestCase):
    def setUp(self):
        self.client = TestClient(main.app)

    def test_report_crash_endpoint(self):
        payload = {
            "device_id": "TEST-DEV-123",
            "app_version": "1.0 (2)",
            "device_model": "Test Phone",
            "android_version": "Android 14 (SDK 34)",
            "error_message": "NullPointerException: Attempt to invoke virtual method on null object",
            "stack_trace": "java.lang.NullPointerException at com.example.spotifyclone.MainActivity.onCreate(MainActivity.kt:42)",
            "log_excerpt": "2026-08-23 19:30:00.000 [main] APP: Starting app\n2026-08-23 19:30:01.000 [main] CRASH: Fatal exception"
        }

        response = self.client.post("/api/diagnostics/crash", json=payload)
        self.assertEqual(200, response.status_code)
        data = response.json()
        self.assertEqual("OK", data.get("status"))

    def test_admin_crashes_protected(self):
        # Without key -> 403 Forbidden
        response = self.client.get("/api/admin/crashes")
        self.assertEqual(403, response.status_code)

if __name__ == "__main__":
    unittest.main()
