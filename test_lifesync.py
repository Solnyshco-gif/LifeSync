import http.client
import json
import tempfile
import threading
import unittest
from pathlib import Path
from urllib.parse import quote
from lifesync import Server, Vault

class LifeSyncTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.vault = Vault(self.tmp.name)
        self.server = Server(("127.0.0.1", 0), self.vault, "test-key", 20)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()
        self.tmp.cleanup()

    def request(self, method, path, body=None, auth=True):
        conn = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        try:
            conn.request(method, path, body, {"Authorization":"Bearer test-key"} if auth else {})
            r = conn.getresponse()
            return r.status, r.read()
        finally:
            conn.close()

    def test_authenticated_backup_and_download(self):
        status, body = self.request("POST", "/api/files?name="+quote("фото.jpg"), b"abc")
        self.assertEqual(status, 201)
        file_id = json.loads(body)["id"]
        self.assertEqual(self.request("GET",f"/api/files/{file_id}"),(200,b"abc"))
        self.assertEqual(json.loads(self.request("GET","/api/files")[1])[0]["name"], "фото.jpg")

    def test_deduplication(self):
        self.assertEqual(self.request("POST","/api/files?name=a",b"xyz")[0],201)
        self.assertEqual(self.request("POST","/api/files?name=a",b"xyz")[0],200)
        self.assertEqual(self.request("POST","/api/files?name=b",b"xyz")[0],201)
        self.assertEqual(len(list(self.vault.objects.iterdir())),1)
        self.assertEqual(len(self.vault.list()),2)

    def test_reject_unauthorized(self):
        self.assertEqual(self.request("GET","/api/files",auth=False)[0],401)
        self.assertEqual(self.request("POST","/api/files?name=a",b"abc",auth=False)[0],401)
        self.assertEqual(self.request("GET","/api/files/1",auth=False)[0],401)
        self.assertEqual(self.vault.list(),[])

    def test_bad_name_and_size(self):
        for name in ["../x", "a/b", "a\\b", ".", "a\n"]:
            self.assertEqual(self.request("POST","/api/files?name="+quote(name,safe=""),b"x")[0],400)
        self.assertEqual(self.request("POST","/api/files?name=a",b"x"*21)[0],413)
        self.assertEqual(self.vault.list(),[])

    def test_empty_file_and_persistence(self):
        self.assertEqual(self.request("POST","/api/files?name=empty",b"")[0],201)
        self.assertEqual(len(Vault(self.tmp.name).list()),1)

    def test_index_page(self):
        status, data = self.request("GET","/",auth=False)
        self.assertEqual(status,200)
        self.assertIn(b"LifeSync",data)

if __name__ == "__main__":
    unittest.main()
