// 来源链接只允许 http/https。javascript:、data:、file: 这类地址不能交给 window.open 或 <a href>。
function safeHttpUrl(value) {
  const text = String(value == null ? "" : value).trim();
  if (!text) return "";
  const base =
    typeof window !== "undefined" && window.location && window.location.href
      ? window.location.href
      : "https://localhost/";
  let parsed;
  try {
    parsed = new URL(text, base);
  } catch (error) {
    return "";
  }
  const protocol = String(parsed.protocol || "").toLowerCase();
  if (protocol !== "http:" && protocol !== "https:") return "";
  return parsed.href;
}

if (typeof module !== "undefined" && module.exports) {
  module.exports = { safeHttpUrl };
}
