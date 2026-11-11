"""Authenticated host management through an authorized ADB loopback tunnel."""
import json
import re
import subprocess
import urllib.error
import urllib.parse
import urllib.request


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, new_url):
        # Credentials belong to this tunnel endpoint, including across 3xx replies.
        return None


class HostApi:
    def __init__(self, adb=None, serial=None, *, host='127.0.0.1', base_url=None):
        if bool(adb) != bool(serial):
            raise ValueError('adb and serial must be supplied together')
        self.adb, self.serial = adb, serial
        self.base_url = base_url or f'http://{host}:47990/api/'
        self._explicit_url = base_url is not None
        self._forward = None
        self._token = None
        self._loaded = False
        self._opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), _NoRedirect())

    def _adb(self, *args, check=True):
        return subprocess.run([str(self.adb), '-s', self.serial, *args], capture_output=True,
                              text=True, encoding='utf-8', errors='replace', timeout=15, check=check)

    def __enter__(self):
        if self.adb and not self._explicit_url:
            self._forward = self._adb('forward', 'tcp:0', 'tcp:47990').stdout.strip()
            self.base_url = f'http://127.0.0.1:{int(self._forward)}/api/'
        return self

    def refresh(self):
        self._token = None
        self._loaded = True
        if not self.adb:
            return
        # This flag is explicit; ordinary service dumps never contain the token.
        result = self._adb('shell', 'dumpsys', 'activity', 'service',
                           'com.alkaidlab.sunshine/.service.SunshineService', '--admin-token', check=False)
        match = re.search(r'^\s*SUNSHINE_ADMIN_TOKEN=([a-f0-9]{64})\s*$', result.stdout, re.MULTILINE)
        if match:
            self._token = match[1]

    def request(self, path, body=None, *, method=None, timeout=8):
        if not self._loaded:
            self.refresh()
        url = self.base_url.rstrip('/') + '/' + path.lstrip('/')
        payload = None if body is None else json.dumps(body).encode('utf-8')
        for attempt in range(2):
            headers = {'Content-Type': 'application/json'}
            if self._token:
                parsed = urllib.parse.urlsplit(url)
                if parsed.scheme != 'http' or parsed.hostname != '127.0.0.1':
                    raise ValueError('Management credentials may only be used with the local ADB tunnel')
                headers['Authorization'] = 'Bearer ' + self._token
            request = urllib.request.Request(url, data=payload, headers=headers, method=method)
            try:
                with self._opener.open(request, timeout=timeout) as response:
                    return json.load(response)
            except urllib.error.HTTPError as error:
                if error.code != 401 or not self.adb or attempt:
                    raise
                error.close()
                self.refresh()
        raise RuntimeError('Management authorization failed')

    def close(self):
        if self._forward:
            try:
                self._adb('forward', '--remove', 'tcp:' + self._forward, check=False)
            except subprocess.SubprocessError:
                pass
            self._forward = None

    def __exit__(self, *exc):
        self.close()
