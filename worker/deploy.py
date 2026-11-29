"""Kitupp aktarıcısını (Cloudflare Worker) GitHub Actions'tan yükler.

Gerekli gizli değer: CF_TOKEN  ("Edit Cloudflare Workers" şablonuyla oluşturulmuş API token)
İsteğe bağlı:       CF_ACCOUNT (Account ID; boşsa token'ın gördüğü ilk hesap kullanılır)
Çıktı: worker/url.txt  (aktarıcının workers.dev adresi)
"""
import json
import os
import random
import string
import sys
import time
import urllib.error
import urllib.request

API = "https://api.cloudflare.com/client/v4"
TOKEN = os.environ.get("CF_TOKEN", "").strip()
NAME = "kitupp"
HERE = os.path.dirname(os.path.abspath(__file__))


def call(method, path, body=None, headers=None, raw=False):
    h = {"Authorization": "Bearer " + TOKEN}
    if headers:
        h.update(headers)
    data = body
    if body is not None and not isinstance(body, (bytes, bytearray)):
        data = json.dumps(body).encode()
        h["Content-Type"] = "application/json"
    req = urllib.request.Request(API + path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            out = r.read()
    except urllib.error.HTTPError as e:
        out = e.read()
    if raw:
        return out
    try:
        return json.loads(out)
    except Exception:
        return {"success": False, "errors": [{"message": out[:300].decode("utf-8", "replace")}]}


def must(res, what):
    if not res.get("success"):
        print(f"HATA ({what}):", json.dumps(res.get("errors"), ensure_ascii=False))
        sys.exit(1)
    return res.get("result")


def main():
    if not TOKEN:
        print("CF_TOKEN yok; GitHub > Settings > Secrets > Actions içine CLOUDFLARE_API_TOKEN ekleyin.")
        sys.exit(1)
    v = call("GET", "/user/tokens/verify")
    print("Token:", "geçerli" if v.get("success") else json.dumps(v.get("errors"), ensure_ascii=False))

    account = os.environ.get("CF_ACCOUNT", "").strip()
    if not account:
        accs = must(call("GET", "/accounts?per_page=5"), "hesap listesi")
        if not accs:
            print("HATA: Token hiçbir hesabı göremiyor.")
            sys.exit(1)
        account = accs[0]["id"]
    print("Hesap:", account[:6] + "…")

    # 1) Worker kodunu yükle (ES module)
    code = open(os.path.join(HERE, "worker.js"), "rb").read()
    boundary = "----kitupp" + "".join(random.choices(string.ascii_letters, k=16))
    meta = json.dumps({"main_module": "worker.js", "compatibility_date": "2024-11-01"}).encode()
    parts = [
        b"--" + boundary.encode() + b"\r\n",
        b'Content-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n',
        meta, b"\r\n",
        b"--" + boundary.encode() + b"\r\n",
        b'Content-Disposition: form-data; name="worker.js"; filename="worker.js"\r\n'
        b"Content-Type: application/javascript+module\r\n\r\n",
        code, b"\r\n",
        b"--" + boundary.encode() + b"--\r\n",
    ]
    body = b"".join(parts)
    must(call("PUT", f"/accounts/{account}/workers/scripts/{NAME}", body,
              {"Content-Type": "multipart/form-data; boundary=" + boundary}), "worker yükleme")
    print("Worker yüklendi.")

    # 2) workers.dev alt alan adı (yoksa oluştur)
    sub = call("GET", f"/accounts/{account}/workers/subdomain")
    name = (sub.get("result") or {}).get("subdomain") if sub.get("success") else None
    if not name:
        cand = "kitupp-" + "".join(random.choices(string.ascii_lowercase + string.digits, k=6))
        must(call("PUT", f"/accounts/{account}/workers/subdomain", {"subdomain": cand}), "workers.dev alt alanı")
        name = cand
    print("workers.dev alt alanı:", name)

    # 3) Worker'ı workers.dev üzerinde yayınla
    must(call("POST", f"/accounts/{account}/workers/scripts/{NAME}/subdomain", {"enabled": True}), "yayınlama")

    url = f"https://{NAME}.{name}.workers.dev"
    with open(os.path.join(HERE, "url.txt"), "w") as f:
        f.write(url + "\n")
    print("Aktarıcı adresi:", url)

    # 4) Deneme (yeni alt alanlarda yayılması bir iki dakika sürebilir)
    for i in range(12):
        try:
            with urllib.request.urlopen(url, timeout=20) as r:
                print("Deneme:", r.status, r.read()[:60].decode("utf-8", "replace"))
                break
        except Exception as e:
            print("Bekleniyor…", type(e).__name__)
            time.sleep(10)
    try:
        with urllib.request.urlopen(url + "/?u=https%3A%2F%2Fturuz.com%2F", timeout=30) as r:
            print("Turuz denemesi:", r.status, len(r.read()), "bayt")
    except Exception as e:
        print("Turuz denemesi başarısız:", e)


if __name__ == "__main__":
    main()
