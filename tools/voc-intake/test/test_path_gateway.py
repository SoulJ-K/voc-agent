"""Real HTTP checks for the two domain mounts, using disposable upstreams."""
import importlib.util
import http.client
import json
from pathlib import Path
import threading
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

MODULE = Path(__file__).parents[1] / 'deploy' / 'path_gateway.py'
spec = importlib.util.spec_from_file_location('path_gateway', MODULE)
gateway = importlib.util.module_from_spec(spec)
spec.loader.exec_module(gateway)


class Upstream(BaseHTTPRequestHandler):
    requests = []

    def log_message(self, *_):
        pass

    def do_GET(self):
        self.requests.append((self.path, dict(self.headers)))
        self.send_response(200)
        self.send_header('Content-Type', 'application/json' if self.path=='/api/timesale' else 'text/html; charset=utf-8')
        self.send_header('Set-Cookie', 'voc_guest_42=abc; Path=/; HttpOnly; SameSite=Strict')
        self.end_headers()
        if self.path=='/api/timesale':
            self.wfile.write(json.dumps({'workspace':{'embedded_url':'/timesale?embedded=1&run_id=11111111-1111-4111-8111-111111111111'},'slack_notification':{'link':'http://127.0.0.1:42/?run_id=11111111-1111-4111-8111-111111111111#timesale'},'body':'원문 http://127.0.0.1:42/ 주소는 그대로 보존'}).encode());return
        self.wfile.write(b'''<script>fetch('/api/view');fetch("/staff/status");const home='http://127.0.0.1:42/';history.replaceState(null,'','/#list');const frame='/timesale?embedded=1&run_id=';const parts='#case/example'.slice(1).split('/');</script><script src='/timesale.js'></script><link href="/timesale.css" rel="stylesheet"><a href="/">Home</a><link href='/case-public/11111111-1111-4111-8111-111111111111/22222222-2222-4222-8222-222222222222/1796920000.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/style.css'><script src='/timesale-public/11111111-1111-4111-8111-111111111111/22222222-2222-4222-8222-222222222222/1796920000.AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA/viewer.js'></script>''')

    def do_POST(self):
        self.requests.append((self.path, dict(self.headers)))
        body = self.rfile.read(int(self.headers['Content-Length']))
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.end_headers()
        self.wfile.write(json.dumps({'url': 'http://127.0.0.1:42/', 'body': body.decode()}).encode())


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None


class GatewayTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.upstream = ThreadingHTTPServer(('127.0.0.1', 0), Upstream)
        threading.Thread(target=cls.upstream.serve_forever, daemon=True).start()
        endpoint = 'http://127.0.0.1:' + str(cls.upstream.server_port)
        cls.server = gateway.make_server('https://ohwhatif.fun', 0, endpoint, endpoint,
                                         rewrite_origins={'http://127.0.0.1:42': None})
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.origin = 'http://127.0.0.1:' + str(cls.server.server_port)

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        cls.server.server_close()
        cls.upstream.shutdown()
        cls.upstream.server_close()

    def request(self, path, data=None, **extra):
        headers = {'Host': 'ohwhatif.fun', 'X-Forwarded-Host': 'ohwhatif.fun',
                   'X-Forwarded-Proto': 'https', **extra}
        if data is not None:
            headers.setdefault('Origin', 'https://ohwhatif.fun')
            headers.setdefault('Content-Type', 'application/json')
        request = urllib.request.Request(self.origin + path, data=data, headers=headers)
        try:
            return urllib.request.build_opener(NoRedirect).open(request, timeout=3)
        except urllib.error.HTTPError as response:
            return response

    def test_mount_redirects_and_homepage_not_intercepted(self):
        for mount in ['/voc', '/support']:
            with self.request(mount) as response:
                self.assertEqual(response.status, 308)
                self.assertEqual(response.headers['Location'], mount + '/')
        for path in ['/', '/jarvis/', '/cards/', '/vocabulary', '/supporting']:
            with self.request(path) as response:
                self.assertEqual(response.status, 404)

    def test_paths_links_and_cookie_are_mounted(self):
        with self.request('/support/') as response:
            body = response.read().decode()
            self.assertEqual(response.status, 200)
            self.assertIn("fetch('/support/api/view')", body)
            self.assertIn('https://ohwhatif.fun/support/', body)
            self.assertIn('Path=/support/', response.headers['Set-Cookie'])
            self.assertIn('Secure', response.headers['Set-Cookie'])
        self.assertEqual(Upstream.requests[-1][0], '/')
        self.assertIn('127.0.0.1:', Upstream.requests[-1][1]['Host'])

    def test_post_body_and_csrf_reach_existing_authentication(self):
        payload = b'{"account":"fake","password":"not-a-real-secret"}'
        with self.request('/voc/staff/login', payload, **{'X-VOC-Token': 'fake-nonce'}) as response:
            body = json.load(response)
            self.assertEqual(response.status, 200)
            self.assertEqual(body['body'], payload.decode())
            self.assertEqual(body['url'], 'https://ohwhatif.fun/voc/')
        self.assertEqual(Upstream.requests[-1][0], '/staff/login')
        self.assertEqual(Upstream.requests[-1][1]['X-Voc-Token'], 'fake-nonce')

    def test_foreign_origin_and_untrusted_forwarding_fail_before_upstream(self):
        before = len(Upstream.requests)
        for headers in [{'Origin': 'https://evil.example'}, {'Host': 'evil.example'},
                        {'X-Forwarded-Proto': 'http'}, {'X-Forwarded-Host': 'evil.example'},
                        {'Sec-Fetch-Site': 'cross-site'}]:
            with self.request('/voc/', **headers) as response:
                self.assertEqual(response.status, 403)
        with self.request('/voc/staff/login', b'{}', Origin='') as response:
            self.assertEqual(response.status, 403)
        self.assertEqual(len(Upstream.requests), before)

    def test_support_cannot_reach_employee_routes_and_paths_are_canonical(self):
        before = len(Upstream.requests)
        for path in ['/support/api/console', '/support/staff/login',
                     '/support/api/resolution-management', '/support/api/resolution-sf-list',
                     '/support/../voc/', '/support/%2e%2e/voc/', '/support//api/view',
                     '/support/api/view?next=/voc/', '/voc/\\staff/login']:
            with self.request(path) as response:
                self.assertIn(response.status, [400, 404])
        self.assertEqual(len(Upstream.requests), before)

    def test_staff_cookie_is_not_forwarded_to_customer(self):
        with self.request('/support/api/view', Cookie='voc_staff_123=private; voc_guest_42=abc') as response:
            self.assertEqual(response.status, 200)
        self.assertEqual(Upstream.requests[-1][1].get('Cookie'), 'voc_guest_42=abc')

    def test_timesale_query_and_embedded_routes_stay_in_the_voc_mount(self):
        run='11111111-1111-4111-8111-111111111111'
        with self.request('/voc?run_id='+run) as response:
            self.assertEqual(response.status,308)
            self.assertEqual(response.headers['Location'],'/voc/?run_id='+run)
        for route in ['/?run_id='+run, '/timesale?embedded=1&run_id='+run]:
            with self.request('/voc'+route) as response:
                self.assertEqual(response.status,200)
                self.assertEqual(Upstream.requests[-1][0],route)
        for query in ['run_id=bad','run_id='+run+'&run_id='+run,'embedded=0&run_id='+run,'embedded=1&run_id='+run+'&next=/staff/login']:
            with self.request('/voc/timesale?'+query) as response:
                self.assertEqual(response.status,400)
        with self.request('/voc/api/console?run_id='+run) as response:self.assertEqual(response.status,400)

    def test_timesale_assets_and_history_references_are_mounted(self):
        with self.request('/voc/timesale') as response:
            body=response.read().decode()
            self.assertIn("src='/voc/timesale.js'",body)
            self.assertIn('href="/voc/timesale.css"',body)
            self.assertIn("history.replaceState(null,'','/voc/#list')",body)
            self.assertIn("'/voc/timesale?embedded=1&run_id='",body)

    def test_route_separators_are_not_urls(self):
        for mount in ['/voc', '/support']:
            with self.request(mount+'/') as response:
                body=response.read().decode()
                self.assertIn(".split('/')",body)
                self.assertNotIn(".split('"+mount+"/')",body)
                self.assertIn('href="'+mount+'/"',body)

    def test_only_url_metadata_is_translated_not_original_inquiry_text(self):
        with self.request('/voc/api/timesale') as response:
            data=json.load(response)
            self.assertEqual(data['workspace']['embedded_url'],'/voc/timesale?embedded=1&run_id=11111111-1111-4111-8111-111111111111')
            self.assertEqual(data['slack_notification']['link'],'https://ohwhatif.fun/voc/?run_id=11111111-1111-4111-8111-111111111111#timesale')
            self.assertEqual(data['body'],'원문 http://127.0.0.1:42/ 주소는 그대로 보존')

    def test_native_logout_without_json_body_is_forwarded(self):
        connection=http.client.HTTPConnection('127.0.0.1',self.server.server_port,timeout=3)
        try:
            connection.request('POST','/voc/staff/logout',headers={'Host':'ohwhatif.fun',
                'Origin':'https://ohwhatif.fun','X-Forwarded-Host':'ohwhatif.fun',
                'X-Forwarded-Proto':'https','X-VOC-Token':'logout-test'})
            response=connection.getresponse()
            self.assertEqual(response.status,200)
            self.assertEqual(json.loads(response.read())['body'],'')
            self.assertEqual(Upstream.requests[-1][0],'/staff/logout')
        finally:
            connection.close()


    def test_signed_customer_routes_are_get_only_and_assets_keep_the_customer_mount(self):
        cap='1796920000.'+'A'*43
        for kind in ['timesale-public','case-public']:
            path='/'+kind+'/11111111-1111-4111-8111-111111111111/22222222-2222-4222-8222-222222222222/'+cap
            for suffix in ['', '/view', '/style.css', '/viewer.js']:
                with self.request('/support'+path+suffix) as response:
                    self.assertEqual(response.status,200)
                    self.assertEqual(Upstream.requests[-1][0],path+suffix)
                    self.assertIn("href='/support/case-public/",response.read().decode())
            with self.request('/support'+path,b'{}') as response:self.assertEqual(response.status,404)
            for suffix in ['/api/console','/staff/login','?next=/voc/','/view/extra']:
                with self.request('/support'+path+suffix) as response:self.assertIn(response.status,[400,404])

    def test_slack_and_customer_document_navigation_allows_only_landing_get(self):
        nav={'Sec-Fetch-Site':'cross-site','Sec-Fetch-Mode':'navigate','Sec-Fetch-Dest':'document'}
        run='11111111-1111-4111-8111-111111111111'
        for path in ['/voc/?run_id='+run,'/support/','/support/case-public/'+run+'/'+run+'/1796920000.'+'A'*43]:
            with self.request(path,**nav) as response:self.assertEqual(response.status,200)
        for path in ['/voc/api/console','/support/api/view']:
            with self.request(path,**nav) as response:self.assertEqual(response.status,403)
        with self.request('/voc/staff/login',b'{}',**nav) as response:self.assertEqual(response.status,403)



    def test_operations_json_automatically_maps_the_separate_customer_upstream(self):
        customer='http://127.0.0.1:'+str(self.upstream.server_port)
        class OtherOperations(BaseHTTPRequestHandler):
            def log_message(self,*args):pass
            def do_GET(self):
                body=json.dumps({'customer_case_url':customer+'/case-public/original-inquiry','body':'원문 '+customer+'/ 그대로'}).encode()
                self.send_response(200);self.send_header('Content-Type','application/json');self.end_headers();self.wfile.write(body)
        operations=ThreadingHTTPServer(('127.0.0.1',0),OtherOperations)
        bridge=gateway.make_server('https://ohwhatif.fun',0,'http://127.0.0.1:'+str(operations.server_port),customer)
        for server in [operations,bridge]:threading.Thread(target=server.serve_forever,daemon=True).start()
        try:
            req=urllib.request.Request('http://127.0.0.1:'+str(bridge.server_port)+'/voc/api/console',headers={'Host':'ohwhatif.fun','X-Forwarded-Host':'ohwhatif.fun','X-Forwarded-Proto':'https'})
            with urllib.request.urlopen(req,timeout=3) as response:data=json.load(response)
            self.assertEqual(data['customer_case_url'],'https://ohwhatif.fun/support/case-public/original-inquiry')
            self.assertEqual(data['body'],'원문 '+customer+'/ 그대로')
        finally:
            for server in [bridge,operations]:server.shutdown();server.server_close()


if __name__ == '__main__':
    unittest.main()
