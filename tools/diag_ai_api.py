# -*- coding: utf-8 -*-
"""模拟 GalleryAI 的真实 AI 请求路径,诊断「AI 分析转圈无结果」。

两段测试:
1. testConnection 同构:8x8 JPEG + "Reply with exactly: OK",max_tokens=8
2. 真实分析同构:768px JPEG + 评议 prompt,max_tokens=1024,thinking disabled

Key 从 ~/.gradle/gradle.properties 读取,不打印明文。
"""
import base64
import io
import json
import re
import sys
import time
import urllib.request

KEY_PATH = r"<home>/.gradle/gradle.properties"
ENDPOINT = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
MODEL = "glm-4v-flash"


def read_key():
    for line in open(KEY_PATH, encoding="utf-8", errors="replace"):
        m = re.match(r"\s*VISION_API_KEY\s*=\s*(\S+)", line)
        if m:
            return m.group(1).strip()
    return None


def tiny_jpeg_b64():
    # 8x8 灰色 JPEG 的手工最小帧不可靠,用 Pillow 生成;无 Pillow 则用 1x1 PNG 伪装会被拒。
    try:
        from PIL import Image
        img = Image.new("RGB", (8, 8), (128, 128, 128))
        buf = io.BytesIO()
        img.save(buf, "JPEG", quality=60)
        return base64.b64encode(buf.getvalue()).decode()
    except ImportError:
        return None


def photo_jpeg_b64():
    """指定测试图(设备导出)压到 768px——模拟 App 的 encodeImage 路径。"""
    from PIL import Image
    cands = [r"<home>/AndroidStudioProjects/GalleryAI/outputs/test_photo.jpg"]
    if not cands:
        return None
    img = Image.open(cands[0]).convert("RGB")
    img.thumbnail((768, 768))
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=80)
    print(f"[photo] {cands[0]} -> {img.width}x{img.height} {len(buf.getvalue())//1024}KB")
    return base64.b64encode(buf.getvalue()).decode()


def post(key, body, timeout=45):
    data = json.dumps(body).encode()
    req = urllib.request.Request(
        ENDPOINT, data=data, method="POST",
        headers={"Content-Type": "application/json",
                 "Authorization": f"Bearer {key}"},
    )
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            payload = json.loads(resp.read().decode())
            dt = time.time() - t0
            content = ""
            try:
                content = payload["choices"][0]["message"]["content"]
            except Exception:
                content = "<no choices>"
            usage = payload.get("usage", {})
            return dt, resp.status, content, usage
    except urllib.error.HTTPError as e:
        body_txt = e.read().decode(errors="replace")[:300]
        return time.time() - t0, e.code, f"HTTPError: {body_txt}", {}
    except Exception as e:
        return time.time() - t0, -1, f"{type(e).__name__}: {e}", {}


def main():
    key = read_key()
    if not key:
        print("!! VISION_API_KEY 未找到")
        sys.exit(1)
    print(f"[key] present, len={len(key)}, head={key[:6]}...")

    b64tiny = tiny_jpeg_b64()
    # --- 测 1:连接测试同构 ---
    if b64tiny:
        body = {
            "model": MODEL,
            "messages": [{"role": "user", "content": [
                {"type": "image_url",
                 "image_url": {"url": f"data:image/jpeg;base64,{b64tiny}"}},
                {"type": "text", "text": "Reply with exactly: OK"},
            ]}],
            "temperature": 0.0, "max_tokens": 8,
            "thinking": {"type": "disabled"},
        }
        dt, code, content, usage = post(key, body)
        print(f"[test1 tiny] {dt:.1f}s http={code} content={content[:60]!r}")

    # --- 测 2:真实分析同构(完整 prompt 简化为评议请求) ---
    b64photo = photo_jpeg_b64()
    if b64photo:
        body = {
            "model": MODEL,
            "messages": [
                {"role": "system", "content":
                    "你是一位摄影评论人。必须只输出一个 JSON 对象,不要 markdown。"
                    "JSON 格式:{\"score\":0到100的整数总分,\"badge\":\"四字以内的评语标签\","
                    "\"summary\":\"评议导语 2~3 句\",\"mood\":\"用 6 到 16 字描述光线与色调氛围\"," 
                    "\"lutPicks\":[{\"id\":\"x\",\"boost\":0.8,\"why\":\"一句话\",\"strength\":0.5}]}"},
                {"role": "user", "content": [
                    {"type": "image_url",
                     "image_url": {"url": f"data:image/jpeg;base64,{b64photo}"}},
                    {"type": "text", "text": "请为这张照片写一段作品评议,并给出 mood。"},
                ]},
            ],
            "temperature": 0.4, "max_tokens": 1024,
            "thinking": {"type": "disabled"},
        }
        dt, code, content, usage = post(key, body, timeout=60)
        print(f"[test2 real] {dt:.1f}s http={code} usage={usage}")
        print(f"  content[:200] = {content[:200]!r}")


if __name__ == "__main__":
    main()
