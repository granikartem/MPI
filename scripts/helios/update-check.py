#!/usr/bin/env python3
"""Read-only smoke check for the deployed application (except login/logout)."""
import http.cookiejar
import json
import pathlib
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

base = pathlib.Path(__file__).resolve().parent
url = 'https://localhost:45125'
context = ssl.create_default_context(cafile=str(base / 'config' / 'tls.crt'))
opener = urllib.request.build_opener(
    urllib.request.HTTPSHandler(context=context),
    urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()),
)


def get_json(path, body=None):
    data = None if body is None else json.dumps(body).encode('utf-8')
    request = urllib.request.Request(url + path, data=data, headers={'Content-Type': 'application/json'})
    with opener.open(request, timeout=10) as response:
        return json.load(response)


def main():
    deadline = time.monotonic() + 180
    while True:
        try:
            health = get_json('/api/health')
            if health.get('status') == 'ok' and health.get('postgres') == 'up' and health.get('mongo') == 'up':
                break
        except (OSError, ValueError):
            pass
        if time.monotonic() >= deadline:
            raise RuntimeError('Health check timed out')
        time.sleep(3)
    print('Health: PostgreSQL and MongoDB up', flush=True)

    with opener.open(url + '/', timeout=10) as response:
        if response.status != 200 or 'text/html' not in response.headers.get('Content-Type', ''):
            raise RuntimeError('Frontend check failed')
        if not response.read(4096):
            raise RuntimeError('Empty frontend response')
    print('Frontend: HTTPS 200', flush=True)

    password = (base / 'config' / 'admin.password').read_text().rstrip('\r\n')
    user = get_json('/api/auth/login', {'login': 'admin', 'password': password})
    try:
        if user.get('role') != 'SUPERUSER' or get_json('/api/auth/me').get('userId') != user.get('userId'):
            raise RuntimeError('Authentication check failed')
        print('Authentication: OK', flush=True)
        organizations = get_json('/api/organizations')
        if not isinstance(organizations, list) or not organizations:
            raise RuntimeError('Registry check requires at least one organization')
        organization = next((o for o in organizations if o.get('subscriptionStatus') == 'ACTIVE'), organizations[0])
        query = urllib.parse.urlencode({'organizationId': organization['id'], 'limit': 1})
        registry = get_json('/api/requests/registry?' + query)
        if not isinstance(registry, dict) or registry.get('organizationId') != organization['id'] or 'summary' not in registry:
            raise RuntimeError('Registry response is invalid')
        print('Registry: OK', flush=True)
    finally:
        request = urllib.request.Request(url + '/api/auth/logout', data=b'', method='POST')
        with opener.open(request, timeout=10):
            pass


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        print(f'Smoke check failed: {type(error).__name__}: {error}', file=sys.stderr)
        sys.exit(1)
