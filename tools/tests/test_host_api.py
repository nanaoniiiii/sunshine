"""Host management boundary tests; ADB calls are mocked and HTTP stays local."""
import contextlib
import json
import pathlib
import subprocess
import sys
import threading
import unittest
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import call, patch

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parents[1]))
from host_api import HostApi


@contextlib.contextmanager
def http_server(respond):
    requests = []

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            self.handle_request()

        def do_POST(self):
            self.handle_request()

        def handle_request(self):
            body = self.rfile.read(int(self.headers.get('Content-Length', '0')))
            requests.append((self.command, self.path, self.headers.get('Authorization'), body))
            status, headers, value = respond(len(requests), requests[-1])
            payload = json.dumps(value).encode('utf-8')
            self.send_response(status)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(payload)))
            for name, value in headers.items():
                self.send_header(name, value)
            self.end_headers()
            self.wfile.write(payload)

        def log_message(self, *_args):
            pass

    server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    thread = threading.Thread(target=lambda: server.serve_forever(poll_interval=0.01), daemon=True)
    thread.start()
    try:
        yield f'http://127.0.0.1:{server.server_port}/api/', requests
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=2)


class HostApiTest(unittest.TestCase):
    token = 'a' * 64
    replacement_token = 'b' * 64

    @staticmethod
    def dump_result(token):
        return subprocess.CompletedProcess([], 0, stdout=f'  SUNSHINE_ADMIN_TOKEN={token}\n', stderr='')

    def test_redirects_never_forward_authenticated_get_or_post(self):
        with http_server(lambda *_: (200, {}, {'target': True})) as (target_url, target_requests):
            for status in (301, 302, 303, 307, 308):
                for method in ('GET', 'POST'):
                    with self.subTest(status=status, method=method):
                        with http_server(lambda *_: (status, {'Location': target_url}, {})) as (origin_url, origin_requests):
                            api = HostApi('unused-adb', 'unit-device', base_url=origin_url)
                            with patch.object(api, '_adb', return_value=self.dump_result(self.token)) as adb:
                                with self.assertRaises(urllib.error.HTTPError) as caught:
                                    api.request('redirect', body={'setting': 'value'} if method == 'POST' else None)
                                self.assertEqual(status, caught.exception.code)
                                caught.exception.close()
                                self.assertEqual(1, adb.call_count)
                            self.assertEqual(1, len(origin_requests))
                            self.assertEqual(method, origin_requests[0][0])
                            self.assertEqual('Bearer ' + self.token, origin_requests[0][2])
                            self.assertEqual([], target_requests)

    def test_401_refreshes_token_and_retries_same_write_once(self):
        def respond(index, _request):
            return (401 if index == 1 else 200), {}, {'saved': index == 2}

        with http_server(respond) as (url, requests):
            api = HostApi('unused-adb', 'unit-device', base_url=url)
            results = [self.dump_result(self.token), self.dump_result(self.replacement_token)]
            with patch.object(api, '_adb', side_effect=results) as adb:
                self.assertEqual({'saved': True}, api.request('config', body={'max_stream_fps': '60'}))
                expected_call = call('shell', 'dumpsys', 'activity', 'service',
                                     'com.alkaidlab.sunshine/.service.SunshineService', '--admin-token', check=False)
                self.assertEqual([expected_call, expected_call], adb.call_args_list)
            self.assertEqual(['Bearer ' + self.token, 'Bearer ' + self.replacement_token],
                             [request[2] for request in requests])
            self.assertEqual(2, len(requests))
            self.assertEqual(requests[0][:2], requests[1][:2])
            self.assertEqual('POST', requests[1][0])
            self.assertEqual(requests[0][3], requests[1][3])
            self.assertEqual({'max_stream_fps': '60'}, json.loads(requests[1][3]))

    def test_second_401_is_returned_without_further_refresh_or_requests(self):
        with http_server(lambda *_: (401, {}, {'error': 'unauthorized'})) as (url, requests):
            api = HostApi('unused-adb', 'unit-device', base_url=url)
            with patch.object(api, '_adb', return_value=self.dump_result(self.token)) as adb:
                with self.assertRaises(urllib.error.HTTPError) as caught:
                    api.request('config')
                self.assertEqual(401, caught.exception.code)
                caught.exception.close()
                self.assertEqual(2, adb.call_count)
            self.assertEqual(2, len(requests))

    def test_credentials_are_rejected_before_opening_non_loopback_or_https_url(self):
        for url in ('http://localhost:47990/api/', 'http://192.0.2.1:47990/api/',
                    'http://127.0.0.2:47990/api/', 'https://127.0.0.1:47990/api/'):
            with self.subTest(url=url):
                api = HostApi('unused-adb', 'unit-device', base_url=url)
                with patch.object(api, '_adb', return_value=self.dump_result(self.token)), \
                        patch.object(api._opener, 'open') as open_request:
                    with self.assertRaisesRegex(ValueError, 'local ADB tunnel'):
                        api.request('config')
                    open_request.assert_not_called()

    def test_localhost_alias_cannot_receive_credentials(self):
        with http_server(lambda *_: (200, {}, {})) as (url, requests):
            api = HostApi('unused-adb', 'unit-device', base_url=url.replace('127.0.0.1', 'localhost'))
            with patch.object(api, '_adb', return_value=self.dump_result(self.token)):
                with self.assertRaises(ValueError):
                    api.request('config')
            self.assertEqual([], requests)


if __name__ == '__main__':
    unittest.main()
