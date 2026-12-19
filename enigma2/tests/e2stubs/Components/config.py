class ConfigElement(object):
	def __init__(self, default):
		self.default = default
		self.value = default
		self.saved_value = None

	def save(self):
		self.saved_value = self.value

	def cancel(self):
		if self.saved_value is not None:
			self.value = self.saved_value


class ConfigText(ConfigElement):
	def __init__(self, default="", fixed_size=True, visible_width=False):
		ConfigElement.__init__(self, default)


class ConfigYesNo(ConfigElement):
	def __init__(self, default=False):
		ConfigElement.__init__(self, default)


class ConfigSubsection(object):
	pass


class _ConfigFile(object):
	saves = 0

	def save(self):
		_ConfigFile.saves += 1


config = ConfigSubsection()
config.plugins = ConfigSubsection()
configfile = _ConfigFile()


class ConfigPassword(ConfigText):
	pass


class ConfigSelection(ConfigElement):
	def __init__(self, choices, default=None):
		self.choices = [c if isinstance(c, tuple) else (c, c) for c in choices]
		keys = [k for k, _ in self.choices]
		ConfigElement.__init__(self, default if default in keys else (keys[0] if keys else None))

	def setChoices(self, choices, default=None):
		self.choices = [c if isinstance(c, tuple) else (c, c) for c in choices]
		keys = [k for k, _ in self.choices]
		if self.value not in keys:
			self.value = default if default in keys else (keys[0] if keys else None)


class ConfigClock(ConfigElement):
	pass


class ConfigNothing(ConfigElement):
	def __init__(self):
		ConfigElement.__init__(self, None)


def getConfigListEntry(*args):
	assert isinstance(args[0], str)
	return args
