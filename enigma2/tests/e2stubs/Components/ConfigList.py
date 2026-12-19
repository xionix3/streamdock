from enigma import eListboxPythonMultiContent
from Components.ActionMap import ActionMap
from Components.GUIComponent import GUIComponent


class ConfigList(GUIComponent):
	def __init__(self, list, session=None):
		GUIComponent.__init__(self)
		self.list = list
		self.onSelectionChanged = []
		self.l = eListboxPythonMultiContent()
		self.l.owner = self
		self.l.setList(list)

	def _changed(self):
		for f in self.onSelectionChanged:
			f()

	def getCurrent(self):
		return self.l.getCurrentSelection()

	def getCurrentIndex(self):
		return self.l.index

	def setCurrentIndex(self, i):
		self.l.index = i
		self._changed()


class ConfigListScreen(object):
	def __init__(self, list, session=None, on_change=None):
		self["config"] = ConfigList(list, session=session)
		# wie OpenPLi: ◀▶ ändern den Wert der gewählten Zeile
		self["config_actions"] = ActionMap(["SetupActions", "KeyboardInputActions"], {
			"left": self.keyLeft, "right": self.keyRight}, -1)

	def keyLeft(self):
		pass

	def keyRight(self):
		pass
