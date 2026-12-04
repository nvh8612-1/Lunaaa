// Trung gian gọi Gemini: đọc GEMINI_KEYS (các khóa cách nhau bằng dấu phẩy),
// tự chuyển sang khóa kế tiếp khi khóa hết quota hoặc không hợp lệ.
const MODEL = "gemini-3.5-flash-lite";
const keys = (Deno.env.get("GEMINI_KEYS") ?? "")
  .split(",")
  .map((k) => k.trim())
  .filter(Boolean);
let next = 0; // khóa đang dùng, nhớ giữa các yêu cầu

function json(obj: unknown, status = 200): Response {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

Deno.serve(async (req) => {
  if (req.method !== "POST") return json({ error: "method" }, 405);

  let body: { messages?: { role?: string; text?: string }[] };
  try {
    body = await req.json();
  } catch {
    return json({ error: "bad json" }, 400);
  }

  const contents = (body.messages ?? []).slice(-20).map((m) => ({
    role: m.role === "model" ? "model" : "user",
    parts: [{ text: String(m.text ?? "").slice(0, 4000) }],
  }));
  if (contents.length === 0) return json({ error: "empty" }, 400);
  if (keys.length === 0) return json({ error: "chưa đặt GEMINI_KEYS" }, 500);

  for (let attempt = 0; attempt < keys.length; attempt++) {
    const idx = (next + attempt) % keys.length;
    const res = await fetch(
      `https://generativelanguage.googleapis.com/v1beta/models/${MODEL}:generateContent`,
      {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-goog-api-key": keys[idx],
        },
        body: JSON.stringify({
          systemInstruction: {
            parts: [{ text: "Luôn trả lời bằng tiếng Việt, rõ ràng và ngắn gọn, trừ khi người dùng yêu cầu ngôn ngữ khác." }],
          },
          contents,
        }),
      },
    );

    if (res.ok) {
      next = idx;
      const data = await res.json();
      const text =
        data?.candidates?.[0]?.content?.parts?.map((p: { text?: string }) => p.text ?? "").join("") ?? "";
      return json({ text });
    }

    // Chỉ ghi số thứ tự khóa, không ghi giá trị khóa
    console.log(`khóa #${idx + 1} trả về ${res.status}`);
    if (![400, 403, 429].includes(res.status)) {
      return json({ error: `lỗi ${res.status}` }, 502);
    }
  }
  return json({ error: "AI tạm hết lượt, thử lại sau" }, 429);
});
