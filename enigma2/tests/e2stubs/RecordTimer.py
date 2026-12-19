class AFTEREVENT(object):
	NONE, STANDBY, DEEPSTANDBY, AUTO = 0, 1, 2, 3


class RecordTimerEntry(object):
	def __init__(self, serviceref, begin, end, name, description, eit, disabled=False, justplay=False, afterEvent=AFTEREVENT.AUTO, **kw):
		assert isinstance(begin, int) and isinstance(end, int)
		self.service_ref, self.begin, self.end, self.name, self.description = serviceref, begin, end, name, description
		self.justplay = justplay
