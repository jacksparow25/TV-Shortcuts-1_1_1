import sys
from PIL import Image, ImageDraw, ImageFont
name, out = sys.argv[1], sys.argv[2]
im = Image.new('RGB', (640, 360), (10, 15, 30))
d = ImageDraw.Draw(im)
d.rounded_rectangle((40, 100, 200, 260), 24, fill=(255, 194, 71))
try:
    f = ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf', 44)
except Exception:
    f = ImageFont.load_default()
d.text((230, 150), name[:14], fill=(255, 255, 255), font=f)
im.save(out)
