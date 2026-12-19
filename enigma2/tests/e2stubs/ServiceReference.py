from enigma import eServiceReference


class ServiceReference(object):
	def __init__(self, ref):
		self.ref = ref if isinstance(ref, eServiceReference) else eServiceReference(ref)
