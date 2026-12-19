# Stub: deferToThread läuft über eTimer (harness.pump), wie Ergebnisse auf der Box erst später ankommen
from enigma import eTimer


class _Reactor(object):
	def callLater(self, delay, fn, *args, **kwargs):
		t = eTimer()
		t.callback.append(lambda: fn(*args, **kwargs))
		t.start(int(delay * 1000), True)
		return t


reactor = _Reactor()
