from enigma import eTimer

JOBS = []


class Deferred(object):
	def __init__(self, fn, args):
		self.fn, self.args = fn, args
		self.callbacks = []
		self.timer = eTimer()
		self.timer.callback.append(self._run)
		self.timer.start(1, True)

	def addCallbacks(self, ok, fail=None):
		self.callbacks.append((ok, fail))
		return self

	def addCallback(self, ok):
		return self.addCallbacks(ok, None)

	def _run(self):
		JOBS.append(self.fn)
		try:
			res, good = self.fn(*self.args), True
		except Exception as e:
			res, good = _Failure(e), False
		for ok, fail in self.callbacks:
			if good:
				res = ok(res) if ok else res
			elif fail:
				res, good = fail(res), True


class _Failure(object):
	def __init__(self, e):
		self.value = e

	def getErrorMessage(self):
		return str(self.value)


def deferToThread(fn, *args):
	return Deferred(fn, args)
