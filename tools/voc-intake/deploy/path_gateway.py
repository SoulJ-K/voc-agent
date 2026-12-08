#!/usr/bin/env python3
"""Mount existing loopback VOC services under /voc and /support behind Caddy.

No data files or credentials are read, and no upstream request is retried.
The public Host/Origin are validated before translating to the private origin.
"""
import argparse
import http.client
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import re
from urllib.parse import urlsplit

RUN_ID = r'[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}'
CUSTOMER_LINK = r'/(?:timesale-public|case-public)/' + RUN_ID + '/' + RUN_ID + r'/[0-9]{10,12}\.[A-Za-z0-9_-]{43}'
URL_FIELDS = {'url', 'embedded_url', 'link', 'customer_case_url', 'legacy_operations_url', 'legacy_customer_url', 'operations', 'customer', 'entry'}
SUPPORT_GET = {'/', '/api/view'}
SUPPORT_POST = {'/api/resolution-intake-preview', '/api/resolution-intake-confirm',
                '/api/resolution-submit', '/api/resolution-answer'}
HOP_HEADERS = {'connection', 'keep-alive', 'proxy-authenticate', 'proxy-authorization',
               'te', 'trailer', 'transfer-encoding', 'upgrade', 'content-length',
               'content-encoding', 'host', 'origin', 'cookie', 'accept-encoding',
               'x-forwarded-host', 'x-forwarded-proto', 'x-forwarded-for',
               'forwarded', 'cf-connecting-ip'}


def make_server(public_origin, port, operations, support, rewrite_origins=None, *, test_only=False, notice='가상 문의로 확인하는 VOC 처리 흐름 · 금전 거래와 메일·문자 발송 없음'):
    public = urlsplit(public_origin)
    valid_origin = (public.scheme == 'http' and public.hostname == '127.0.0.1' and public.port is not None) if test_only else (public.scheme == 'https' and public.hostname and public.port is None)
    if not valid_origin or public.path or public.query or public.fragment or public.username:
        raise ValueError('A single HTTPS public origin is required')
    upstreams = {'/voc': urlsplit(operations), '/support': urlsplit(support)}
    for endpoint in upstreams.values():
        if endpoint.scheme != 'http' or endpoint.hostname != '127.0.0.1' or not endpoint.port or endpoint.path or endpoint.query or endpoint.fragment or endpoint.username:
            raise ValueError('Only explicitly configured loopback services are permitted')

    class Handler(BaseHTTPRequestHandler):
        server_version = 'VOC'

        def log_message(self, *_):
            pass  # No passwords, bodies, tokens, cookies or request URLs in logs.

        def reply(self, status, body='요청을 확인해 주세요.', location=None):
            raw = body.encode()
            self.send_response(status)
            self.send_header('Content-Type', 'text/plain; charset=utf-8')
            self.send_header('Cache-Control', 'no-store')
            self.send_header('X-Content-Type-Options', 'nosniff')
            if location:
                self.send_header('Location', location)
            self.send_header('Content-Length', str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self):
            self.proxy()

        def do_POST(self):
            self.proxy()

        def proxy(self):
            self.connection.settimeout(15)
            headers = self.headers
            required = ['Host'] if test_only else ['Host', 'X-Forwarded-Host', 'X-Forwarded-Proto']
            if any(len(headers.get_all(name, [])) != 1 for name in required):
                return self.reply(403)
            if (headers.get('Host') != public.netloc or not test_only and (headers.get('X-Forwarded-Host') != public.netloc
                    or headers.get('X-Forwarded-Proto') != 'https')):
                return self.reply(403)
            origin = headers.get('Origin')
            if origin is not None and origin != public_origin:
                return self.reply(403)
            if self.command == 'POST' and origin != public_origin:
                return self.reply(403)
            parsed = urlsplit(self.path)
            path, query = parsed.path, parsed.query
            if parsed.scheme or parsed.netloc or parsed.fragment or any(c in self.path for c in ['%', '\\', '#']) or '//' in path or any(p in ['.', '..'] for p in path.split('/')):
                return self.reply(400)
            mount = next((p for p in upstreams if path == p or path.startswith(p + '/')), None)
            if mount is None:
                return self.reply(404)
            if path == mount:
                if query and not (self.command == 'GET' and mount == '/voc' and re.fullmatch('run_id=' + RUN_ID, query)):
                    return self.reply(400)
                return self.reply(308, '', mount + '/' + ('?' + query if query else ''))
            route = path[len(mount):]
            if query:
                allowed_query = (self.command == 'GET' and mount == '/voc' and
                    (route == '/' and re.fullmatch('run_id=' + RUN_ID, query) or
                     route == '/timesale' and re.fullmatch('embedded=1&run_id=' + RUN_ID, query)))
                if not allowed_query:
                    return self.reply(400)
            signed_customer = re.fullmatch(CUSTOMER_LINK + r'(?:/(?:view|style\.css|viewer\.js))?', route) is not None
            navigation = (self.command == 'GET' and headers.get('Sec-Fetch-Mode') == 'navigate'
                          and headers.get('Sec-Fetch-Dest') == 'document'
                          and (route == '/' or mount == '/support' and re.fullmatch(CUSTOMER_LINK, route)))
            if headers.get('Sec-Fetch-Site') not in [None, 'none', 'same-origin'] and not (headers.get('Sec-Fetch-Site') == 'cross-site' and navigation):
                return self.reply(403)
            if mount == '/support' and route not in (SUPPORT_GET if self.command == 'GET' else SUPPORT_POST) and not (self.command == 'GET' and signed_customer):
                return self.reply(404)
            if self.command == 'GET' and (headers.get('Content-Length') not in [None, '0'] or headers.get('Transfer-Encoding')):
                return self.reply(400)
            body = None
            if self.command == 'POST':
                lengths = headers.get_all('Content-Length', [])
                logout = mount == '/voc' and route == '/staff/logout'
                if headers.get('Transfer-Encoding') or (logout and lengths not in [[], ['0']]) or (not logout and (len(lengths) != 1 or not lengths[0].isdigit())):
                    return self.reply(400)
                length = int(lengths[0]) if lengths else 0
                if length > 65536:
                    return self.reply(413)
                if not logout and headers.get('Content-Type') != 'application/json':
                    return self.reply(415)
                body = self.rfile.read(length)
                if len(body) != length:
                    return self.reply(400)
            endpoint = upstreams[mount]
            upstream_origin = 'http://' + endpoint.netloc
            translated = {k: v for k, v in headers.items() if k.lower() not in HOP_HEADERS}
            translated['Host'] = endpoint.netloc
            if origin:
                translated['Origin'] = upstream_origin
            cookie_prefix = 'voc_staff_' if mount == '/voc' else 'voc_guest_'
            cookies = [part.strip() for part in headers.get('Cookie', '').split(';')
                       if re.match(re.escape(cookie_prefix) + r'[a-zA-Z0-9_]+=', part.strip())]
            if cookies:
                translated['Cookie'] = '; '.join(cookies)
            connection = http.client.HTTPConnection(endpoint.hostname, endpoint.port, timeout=60)
            try:
                connection.request(self.command, route + ('?' + query if query else ''), body=body, headers=translated)
                response = connection.getresponse()
                raw = response.read(8 * 1024 * 1024 + 1)
                if len(raw) > 8 * 1024 * 1024:
                    return self.reply(502, '화면 응답 크기를 확인해 주세요.')
                content_type = response.getheader('Content-Type', '')
                mappings = {'http://' + ep.netloc: public_origin + name for name, ep in upstreams.items()}
                mappings[upstream_origin] = public_origin + mount
                mappings.update({k: v or public_origin + mount for k, v in (rewrite_origins or {}).items()})

                def rewrite_url(value):
                    for old, new in mappings.items():
                        if value == old or value.startswith(old + '/'):
                            return new + value[len(old):]
                    if value.startswith('/') and not value.startswith('//') and not value.startswith(mount + '/'):
                        return mount + value
                    return value

                if 'text/html' in content_type or 'javascript' in content_type or 'text/css' in content_type:
                    text = raw.decode('utf-8')
                    for old, new in mappings.items():
                        text = text.replace(old, new)
                    # A slash used by split('/') is a separator, not a root URL.
                    text = re.sub(r'''(["'`])(/(?:api/|staff/|case-public/|timesale-public/|timesale(?=[.?/#"'`])|presentation(?=[?#"'`])|(?=[?#])))''', lambda m: m[1] + mount + m[2], text)
                    if 'text/html' in content_type:
                        text = re.sub(r'''(\b(?:href|src|action)\s*=\s*["'])/(?=["'])''', lambda m: m[1] + mount + '/', text)
                        import html
                        text = re.sub(r'(<body[^>]*>)', lambda m: m[1] + '<p role="note">' + html.escape(notice) + '</p>', text, count=1)
                    raw = text.encode()
                elif 'application/json' in content_type:
                    def rewrite_json(value):
                        if isinstance(value, dict):
                            return {k: rewrite_url(v) if k in URL_FIELDS and isinstance(v, str) else rewrite_json(v) for k, v in value.items()}
                        if isinstance(value, list):
                            return [rewrite_json(v) for v in value]
                        return value
                    raw = json.dumps(rewrite_json(json.loads(raw)), ensure_ascii=False).encode()
                self.send_response(response.status)
                for key, value in response.getheaders():
                    if key.lower() in HOP_HEADERS | {'server', 'date', 'set-cookie', 'location'}:
                        continue
                    self.send_header(key, value)
                for key, value in response.getheaders():
                    if key.lower() == 'set-cookie':
                        value = re.sub(r'(?i)(;\s*Path=)/(?=;|$)', lambda m: m[1] + mount + '/', value)
                        if not test_only and not re.search(r'(?i);\s*Secure(?:;|$)', value):
                            value += '; Secure'
                        self.send_header('Set-Cookie', value)
                    if key.lower() == 'location':
                        self.send_header('Location', mount + value if value.startswith('/') else rewrite_url(value))
                self.send_header('Content-Length', str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)
            except (OSError, http.client.HTTPException, ValueError):
                self.reply(502, '문의 서비스 연결을 확인해 주세요.')
            finally:
                connection.close()

    server = ThreadingHTTPServer(('127.0.0.1', port), Handler)
    server.daemon_threads = True
    return server


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--origin', required=True)
    parser.add_argument('--port', type=int, default=48760)
    parser.add_argument('--operations', default='http://127.0.0.1:48765')
    parser.add_argument('--support', default='http://127.0.0.1:48766')
    parser.add_argument('--notice', default='가상 문의로 확인하는 VOC 처리 흐름 · 금전 거래와 메일·문자 발송 없음')
    args = parser.parse_args()
    make_server(args.origin, args.port, args.operations, args.support, notice=args.notice).serve_forever()
