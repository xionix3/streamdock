# Zeichnet die echten Plugin-Bildschirme (mit Vorführ-Daten) als Bilder – Ansatz und Zeichencode aus dem
# Jellyfin-Plugin für Enigma2. Aufruf: python3 tests/screenshots.py [Ausgabeordner]
import os
import sys
import xml.etree.ElementTree as ET

from harness import Session, press, pump  # sets up sys.path and the Enigma2 stubs
import enigma  # noqa: E402
from PIL import Image, ImageDraw, ImageFont  # noqa: E402

from Components.GUIComponent import GUIComponent  # noqa: E402
from Components.ConfigList import ConfigList  # noqa: E402
from Components.Label import Label  # noqa: E402
from Components import config as cfgmod  # noqa: E402
from Components.MenuList import MenuList  # noqa: E402
from Components.Pixmap import Pixmap  # noqa: E402
from Components.ProgressBar import ProgressBar  # noqa: E402
from Components.ScrollLabel import ScrollLabel  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.abspath(sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "screenshots"))
FONT = os.environ.get("PREVIEW_FONT", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")
_fonts = {}


def font(size):
	size = max(8, int(size * 0.92))
	if size not in _fonts:
		try:
			_fonts[size] = ImageFont.truetype(FONT, size)
		except IOError:
			_fonts[size] = ImageFont.load_default()
	return _fonts[size]


def parse_color(v, default=None):
	if v is None:
		return default
	if isinstance(v, int):
		return ((v >> 16) & 255, (v >> 8) & 255, v & 255, 255 - ((v >> 24) & 255))
	v = v.lstrip("#")
	a = int(v[0:2], 16) if len(v) == 8 else 0
	return (int(v[-6:-4], 16), int(v[-4:-2], 16), int(v[-2:], 16), 255 - a)


def xy(el, attr):
	return [int(n) for n in el.get(attr).split(",")]


def wrap(d, text, f, width, nowrap=False):
	lines = []
	for para in text.split("\n"):
		if nowrap:
			lines.append(para)
			continue
		cur = ""
		for word in para.split(" "):
			test = (cur + " " + word).strip() if cur else word
			if d.textlength(test, font=f) > width and cur:
				lines.append(cur)
				cur = word
			else:
				cur = test
		lines.append(cur)
	return lines


def draw_text(d, box, text, size, color, halign="left", valign="top", nowrap=False, wrap_ok=True):
	x, y, w, h = box
	if not text:
		return
	f = font(size)
	lines = wrap(d, text, f, w - 4, nowrap or not wrap_ok)
	lh = int(f.size * 1.22)
	max_lines = max(1, h // lh)
	if len(lines) > max_lines:
		lines = lines[:max_lines]
	total = lh * len(lines)
	ty = y if valign == "top" else (y + (h - total) // 2 if valign == "center" else y + h - total)
	for ln in lines:
		while ln and d.textlength(ln, font=f) > w:
			ln = ln[:-2] + "…" if len(ln) > 2 else ""
		if halign == "center":
			d.text((x + w / 2, ty), ln, font=f, fill=color, anchor="ma")
		elif halign == "right":
			d.text((x + w, ty), ln, font=f, fill=color, anchor="ra")
		else:
			d.text((x, ty), ln, font=f, fill=color, anchor="la")
		ty += lh


def draw_list(img, el, comp):
	x, y = xy(el, "position")
	w, h = xy(el, "size")
	ih = comp.l.item_height or int(el.get("itemHeight", 50))
	rows = comp.list or []
	sel = comp.l.index
	visible = max(1, h // ih)
	top = max(0, sel - visible + 1)
	bg = parse_color(el.get("backgroundColor"), (0, 0, 0, 0)) if el.get("transparent") != "1" else (0, 0, 0, 0)
	bg_sel = parse_color(el.get("backgroundColorSelected"), (0, 164, 220, 255))
	fg = parse_color(el.get("foregroundColor"), (240, 240, 240, 255))
	fg_sel = parse_color(el.get("foregroundColorSelected"), (255, 255, 255, 255))
	layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
	d = ImageDraw.Draw(layer)
	d.rectangle([x, y, x + w - 1, y + h - 1], fill=bg)
	for n, row in enumerate(rows[top:top + visible]):
		ry = y + n * ih
		selected = top + n == sel and getattr(comp, "sel_enabled", True)
		if selected:
			d.rectangle([x, ry, x + w - 1, ry + ih - 1], fill=bg_sel)
		for e in row[1:]:
			kind = e[0]
			ex, ey, ew, eh = x + e[1], ry + e[2], e[3], e[4]
			if kind == 0:  # text
				flags = e[6]
				bc = e[11] if selected and e[11] is not None else e[10]
				if bc is not None:
					d.rectangle([ex, ey, ex + ew - 1, ey + eh - 1], fill=parse_color(bc))
				col = e[9] if selected and e[9] is not None else e[8]
				color = parse_color(col, fg_sel if selected else fg) if col is not None else (fg_sel if selected else fg)
				size = comp.l.fonts.get(e[5]).size if comp.l.fonts.get(e[5]) else 26
				halign = "right" if flags & enigma.RT_HALIGN_RIGHT else ("center" if flags & enigma.RT_HALIGN_CENTER else "left")
				valign = "center" if flags & enigma.RT_VALIGN_CENTER else ("bottom" if flags & enigma.RT_VALIGN_BOTTOM else "top")
				draw_text(d, (ex, ey, ew, eh), e[7], size, color, halign, valign, wrap_ok=bool(flags & enigma.RT_WRAP))
			elif kind == 4 and e[5] is not None:  # pixmap
				pic = Image.open(e[5].path).convert("RGBA")
				pic.thumbnail((ew, eh))
				layer.alpha_composite(pic, (ex, ey))
			elif kind == 1:  # progress
				d.rectangle([ex, ey, ex + ew - 1, ey + eh - 1], fill=parse_color(e[9], (0, 0, 0, 255)))
				done = int(ew * (e[5] or 0) / 100.0)
				if done > 0:  # 0 % (Sendung beginnt gerade) – sonst ungültiges Rechteck
					d.rectangle([ex, ey, ex + done - 1, ey + eh - 1], fill=parse_color(e[7], (0, 164, 220, 255)))
	img.alpha_composite(layer)


def config_text(el):
	if isinstance(el, cfgmod.ConfigPassword):
		return "\u2022" * len(el.value or "")
	if isinstance(el, cfgmod.ConfigSelection):
		return dict(el.choices).get(el.value, str(el.value))
	if isinstance(el, cfgmod.ConfigYesNo):
		return "ja" if el.value else "nein"
	if isinstance(el, cfgmod.ConfigNothing):
		return ""
	return str(el.value if el.value is not None else "")


def draw_config(img, el, comp):
	"""ConfigList wie im OpenPLi-Standard: Name links, Wert rechts."""
	x, y = xy(el, "position")
	w, h = xy(el, "size")
	ih = int(el.get("itemHeight", 50))
	size = int(el.get("font", "Regular;28").split(";")[1])
	rows = comp.list or []
	sel = comp.l.index
	visible = max(1, h // ih)
	top = max(0, sel - visible + 1)
	bg_sel = parse_color(el.get("backgroundColorSelected"), (0, 164, 220, 255))
	fg = parse_color(el.get("foregroundColor"), (240, 240, 240, 255))
	layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
	d = ImageDraw.Draw(layer)
	for n, row in enumerate(rows[top:top + visible]):
		ry = y + n * ih
		if top + n == sel:
			d.rectangle([x, ry, x + w - 1, ry + ih - 1], fill=bg_sel)
		draw_text(d, (x + 16, ry, w * 0.6, ih), row[0], size, fg, "left", "center", True)
		if len(row) > 1:
			draw_text(d, (x + w * 0.55, ry, w * 0.45 - 16, ih), config_text(row[1]), size, fg, "right", "center", True)
	img.alpha_composite(layer)


_png = {}


def live_picture(w, h):
	"""Ersatz für das Live-Bild: Landschaft mit Sonne (erzeugt)."""
	img = Image.new("RGBA", (w, h), (30, 60, 110, 255))
	d = ImageDraw.Draw(img)
	for y in range(h):
		f = y / float(h)
		d.line([(0, y), (w, y)], fill=(int(40 + 140 * f), int(80 + 60 * f), int(150 - 40 * f), 255))
	d.ellipse([w * 0.62, h * 0.12, w * 0.82, h * 0.48], fill=(255, 225, 160, 255))
	d.polygon([(0, h), (w * 0.25, h * 0.55), (w * 0.45, h * 0.8), (w * 0.7, h * 0.5), (w, h * 0.85), (w, h)], fill=(25, 45, 40, 255))
	return img


def skin_png(path, w, h):
	key = (path, w, h)
	if key not in _png:
		_png[key] = Image.open(path).convert("RGBA").resize((w, h), Image.LANCZOS)
	return _png[key]


def render(scr, name, background=None):
	root = ET.fromstring(scr.skin)
	sx, sy = xy(root, "position")
	sw, sh = xy(root, "size")
	W, H = enigma.DESKTOP
	img = background.copy() if background is not None else Image.new("RGBA", (W, H), (0, 0, 0, 255))
	canvas = Image.new("RGBA", (sw, sh), parse_color(root.get("backgroundColor"), (0, 0, 0, 255)))
	for el in sorted(list(root), key=lambda e: int(e.get("zPosition") or 0)):
		if not el.get("position") or not el.get("size"):
			continue
		x, y = xy(el, "position")
		w, h = xy(el, "size")
		name_ = el.get("name")
		comp = scr.get(name_) if name_ else None
		if isinstance(comp, GUIComponent) and comp.instance is not None and comp.instance.pos is not None:
			x, y = comp.instance.pos  # moved at runtime (selection frames, badges ...)
		layer = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
		d = ImageDraw.Draw(layer)
		bg = parse_color(el.get("backgroundColor"))
		if el.tag == "ePixmap":
			canvas.alpha_composite(skin_png(el.get("pixmap"), w, h), (x, y))
			continue
		if el.tag == "eLabel":
			d.rectangle([x, y, x + w - 1, y + h - 1], fill=bg)
			canvas.alpha_composite(layer)
			continue
		if el.get("source") == "session.VideoPicture":
			canvas.alpha_composite(live_picture(w, h), (x, y))
			continue
		if el.get("source") == "global.CurrentTime":
			draw_text(d, (x, y, w, h), "20:15", int(el.get("font").split(";")[1]), parse_color(el.get("foregroundColor")), "right", "center")
			canvas.alpha_composite(layer)
			continue
		if not isinstance(comp, GUIComponent) or not comp.visible:
			continue
		if isinstance(comp, MenuList):
			draw_list(canvas, el, comp)
			continue
		if isinstance(comp, ConfigList):
			draw_config(canvas, el, comp)
			continue
		if isinstance(comp, Pixmap):
			pix = comp.instance.pixmap if comp.instance else None
			path = pix.path if pix is not None else el.get("pixmap")  # skin pixmap until setPixmap
			if path:
				pic = Image.open(path).convert("RGBA")
				pic = pic.resize((w, h), Image.LANCZOS) if el.get("scale") == "1" else pic
				if el.get("alphatest") != "blend":
					pic.putalpha(255)
				canvas.alpha_composite(pic, (x, y))
			continue
		if isinstance(comp, ProgressBar):
			d.rectangle([x, y, x + w - 1, y + h - 1], fill=bg or (0, 0, 0, 120))
			done = int(w * (comp.value or 0) / 100.0)
			if done > 0:  # 0 % (Sendung beginnt gerade) – sonst ungültiges Rechteck
				d.rectangle([x, y, x + done - 1, y + h - 1], fill=parse_color(el.get("foregroundColor")))
			canvas.alpha_composite(layer)
			continue
		if isinstance(comp, (Label, ScrollLabel)):
			if el.get("transparent") != "1" and bg:
				d.rectangle([x, y, x + w - 1, y + h - 1], fill=bg)
			size = int(el.get("font", "Regular;28").split(";")[1])
			fg = comp.instance.fg if comp.instance is not None and comp.instance.fg is not None else el.get("foregroundColor")
			draw_text(d, (x, y, w, h), comp.text, size, parse_color(fg, (240, 240, 240, 255)),
				el.get("halign", "left"), "top" if isinstance(comp, ScrollLabel) else el.get("valign", "top"), el.get("noWrap") == "1")
			canvas.alpha_composite(layer)
	img.alpha_composite(canvas, (sx, sy))
	os.makedirs(OUT, exist_ok=True)
	path = os.path.join(OUT, name + ".jpg")
	img.convert("RGB").resize((1280, 720), Image.LANCZOS).save(path, quality=90)
	print(path)
	return img


def render_choice(box, name, background):
	"""ChoiceBox in a neutral dialog look (the real one comes from the user's skin)."""
	img = background.copy()
	W, H = img.size
	rows = box.list
	rh = 54
	w, h = 760, 90 + rh * len(rows) + 30
	x, y = (W - w) // 2, (H - h) // 2
	layer = Image.new("RGBA", img.size, (0, 0, 0, 0))
	d = ImageDraw.Draw(layer)
	d.rounded_rectangle([x, y, x + w, y + h], radius=18, fill=(26, 26, 36, 245), outline=(255, 255, 255, 60), width=2)
	draw_text(d, (x + 30, y + 22, w - 60, 50), box.dlg_title, 34, (240, 240, 240, 255))
	for i, row in enumerate(rows):
		ry = y + 90 + i * rh
		if i == box.selection:
			d.rounded_rectangle([x + 16, ry, x + w - 16, ry + rh - 6], radius=12, fill=(0, 164, 220, 255))
		draw_text(d, (x + 36, ry, w - 72, rh - 6), row[0], 28, (245, 245, 245, 255), valign="center", nowrap=True)
	img.alpha_composite(layer)
	path = os.path.join(OUT, name + ".jpg")
	img.convert("RGB").resize((1280, 720), Image.LANCZOS).save(path, quality=90)
	print(path)


def settle(cond=None, timeout=10):
	pump(cond, timeout=timeout)
	pump(timeout=0.3)


def main():
	import tempfile
	import demo
	import plugin
	import sdupdate
	sdupdate.STATE_DIR = tempfile.mkdtemp(prefix="sdshots-")
	enigma.DESKTOP[:] = [1920, 1080]
	demo.make_logos()
	box = demo.DemoBox()
	plugin.cfg.source.value = "account"
	plugin.cfg.acc_token.value = "demo"
	plugin.cfg.acc_name.value = "Patrick"
	plugin.cfg.acc_server.value = "http://192.168.1.20:8787"
	plugin.cfg.last_group.value = "Österreich"
	plugin.set_sources([{"id": "a1", "name": "Mein Anbieter"}, {"id": "b2", "name": "Zweitanbieter"}])
	plugin._box["box"], plugin._box["key"] = box, plugin._box_key()
	s = Session()
	s.open(plugin.StreamDockMain)
	main_ = s.top
	settle(lambda: main_.rows and main_.rows[0]["t"] == "ch")
	main_["list"].moveToIndex(1)
	settle()
	render(main_, "01-live-tv")
	press(main_, "left")
	settle(lambda: main_.group == "Favoriten" and main_.rows)
	press(main_, "left")
	press(main_, "down")
	press(main_, "down")
	render(main_, "02-seitenleiste")
	press(main_, "ok")
	settle(lambda: main_.section == "guide" and main_.rows)
	press(main_, "right")
	press(main_, "right")
	main_["list"].moveToIndex(3)
	settle()
	render(main_, "03-tv-programm")
	main_.search("zeit")
	settle(lambda: main_.section == "search" and main_.rows)
	press(main_, "right")
	settle()
	main_["list"].moveToIndex(1)
	render(main_, "04-suche")
	main_.show_live("Österreich")
	settle(lambda: main_.section == "live" and main_.rows)
	main_["list"].moveToIndex(4)
	press(main_, "yellow")
	prog = s.top
	settle(lambda: prog.progs)
	prog["list"].moveToIndex(2)
	press(prog, "yellow")
	render(prog, "05-programm")
	past = s.open(type(prog), prog.box, prog.box.by_id["101"], True)
	settle(lambda: past.progs and past.progs[0].get("past"))
	render(past, "05-vergangene-sendungen")
	past.close()
	press(prog, "cancel")
	main_.show_lists()
	settle()
	main_["list"].moveToIndex(1)
	settle()
	render(main_, "06-senderlisten")
	main_.open_section("all")
	br = s.top
	settle(lambda: br.cat_rows and br.chans)
	press(br, "right")
	press(br, "ok")
	press(br, "ok")
	press(br, "left")
	press(br, "down")
	settle(lambda: br.cur_cid == "DE| Deutschland HD")
	press(br, "right")
	press(br, "down")
	press(br, "ok")
	settle()
	br.toast("")
	render(br, "07-alle-sender")
	press(br, "menu")
	from harness import choose
	choose(s, "Markierungen aufheben")
	press(br, "cancel")
	settle()
	cat = plugin.StreamDockCategories(s, "SERIES")
	s.stack.append(cat)
	from harness import check_skin
	check_skin(cat)
	for f in cat.onLayoutFinish:
		if f.__name__ != "load":
			f()
	cat.loaded([("1", "DE | Netflix Serien"), ("2", "EN | Netflix Series"), ("3", "DE | Krimi"), ("4", "Comedy"),
				("5", "DE | Amazon Prime"), ("6", "TR | Dizi"), ("7", "DE | Dokumentationen"), ("8", "Kids")])
	cat.sel.update(["1", "3"])
	cat.refresh()
	render(cat, "08-kategorien")
	s.stack.remove(cat)
	plugin.cfg.acc_user.value = "patrick"
	plugin.cfg.acc_pass.value = "geheim123"
	setup = plugin.StreamDockSetup(s)
	s.stack.append(setup)
	check_skin(setup)
	for f in setup.onLayoutFinish:
		f()
	render(setup, "09-einstellungen")
	s.stack.remove(setup)
	# Mit Handy anmelden: QR-Code der Box (Empfänger nur zum Schein)
	class _Rec(object):
		result = None

		def __init__(self, *a, **k):
			pass

		def start(self):
			return "http://192.168.1.40:8790/pair?k=Vorfuehrung"

		def stop(self):
			pass
	plugin.sdpair.Receiver = _Rec
	pair = plugin.StreamDockPair(s)
	s.stack.append(pair)
	check_skin(pair)
	for f in pair.onLayoutFinish:
		f()
	render(pair, "10-mit-handy-anmelden")
	pair.poll.stop()
	s.stack.remove(pair)
	from harness import SKIN_ERRORS
	from Components.ActionMap import WARNINGS
	for e in SKIN_ERRORS + WARNINGS:
		print("WARNUNG:", e)


if __name__ == "__main__":
	main()
