// Kitupp Google aktarıcısı: turuz.com ve archive.org dosyalarını Google sunucularından çeker.
// Yanıt base64 metindir; uygulama bunu asıl dosyaya çevirir.
function doGet(e) {
  var u = (e && e.parameter && e.parameter.u) || '';
  if (!u) return ContentService.createTextOutput('Kitupp aktarici calisiyor');
  if (!/^https?:\/\/([a-z0-9-]+\.)*(turuz\.com|archive\.org)\//i.test(u)) {
    return ContentService.createTextOutput('ERR 403 izin verilmeyen adres');
  }
  try {
    var r = UrlFetchApp.fetch(u, {
      muteHttpExceptions: true,
      followRedirects: true,
      headers: {
        'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36',
        'Referer': 'https://turuz.com/'
      }
    });
    var code = r.getResponseCode();
    if (code >= 400) return ContentService.createTextOutput('ERR ' + code);
    return ContentService.createTextOutput(Utilities.base64Encode(r.getContent()));
  } catch (err) {
    return ContentService.createTextOutput('ERR ' + err);
  }
}
