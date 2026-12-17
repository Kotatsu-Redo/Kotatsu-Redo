/**
 * Kotatsu-Redo link worker.
 *
 * Two jobs, no UI:
 *
 *  1. Serve /.well-known/assetlinks.json, which is what lets Android verify this domain as an App
 *     Link for the app. Once verified, tapping a /manga link opens the app directly - the request
 *     never even reaches this worker.
 *  2. Redirect /manga?... to the kotatsu:// scheme, for everyone the verified path doesn't cover:
 *     other browsers, desktop, a sideloaded build signed with a different key.
 *
 * Anything else redirects to the repo.
 */

const APP_SCHEME = 'kotatsu://manga';
const FALLBACK_URL = 'https://github.com/Kotatsu-Redo/Kotatsu-Redo';

/**
 * SHA-256 fingerprints of the signing certificates, read from the built APKs with
 * `apksigner verify --print-certs`. Verification fails silently if these drift from the keys the
 * app is actually signed with, so they have to be updated if the keystore ever changes.
 */
const ASSET_LINKS = [
	{
		relation: ['delegate_permission/common.handle_all_urls'],
		target: {
			namespace: 'android_app',
			package_name: 'io.github.kotatsuredo.kotatsu',
			sha256_cert_fingerprints: [
				'FF:D9:C9:91:06:64:07:69:3C:F4:6E:46:9F:EA:DB:88:8D:33:FB:B2:FB:A7:7E:A3:79:B0:CA:12:A3:5C:66:1A',
			],
		},
	},
	{
		relation: ['delegate_permission/common.handle_all_urls'],
		target: {
			namespace: 'android_app',
			package_name: 'io.github.kotatsuredo.kotatsu.nightly',
			sha256_cert_fingerprints: [
				'FF:D9:C9:91:06:64:07:69:3C:F4:6E:46:9F:EA:DB:88:8D:33:FB:B2:FB:A7:7E:A3:79:B0:CA:12:A3:5C:66:1A',
			],
		},
	},
	{
		relation: ['delegate_permission/common.handle_all_urls'],
		target: {
			namespace: 'android_app',
			package_name: 'io.github.kotatsuredo.kotatsu.debug',
			sha256_cert_fingerprints: [
				'26:C8:47:BD:C1:BD:94:C3:40:D9:24:76:CA:1A:EA:8E:40:6E:AF:C8:65:E8:B6:ED:54:AB:70:25:53:FB:5F:4D',
			],
		},
	},
];

function redirect(location) {
	return new Response(null, {
		status: 302,
		headers: {
			Location: location,
			'Cache-Control': 'no-store',
		},
	});
}

export default {
	fetch(request) {
		const url = new URL(request.url);

		if (url.pathname === '/.well-known/assetlinks.json') {
			return new Response(JSON.stringify(ASSET_LINKS), {
				headers: {
					// Android's verifier requires this exact content type, over https, with no redirect.
					'Content-Type': 'application/json',
					'Cache-Control': 'public, max-age=3600',
				},
			});
		}

		if (url.pathname === '/manga') {
			// Only forward links that carry enough to identify something, so a bare /manga does not
			// bounce people into an app error.
			if (url.searchParams.has('source') || url.searchParams.has('id')) {
				return redirect(APP_SCHEME + url.search);
			}
		}

		return redirect(FALLBACK_URL);
	},
};
