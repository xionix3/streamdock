notifications = []


def AddNotification(screen, *args, **kwargs):
	notifications.append((None, screen, args, kwargs))


def AddNotificationWithCallback(fnc, screen, *args, **kwargs):
	notifications.append((fnc, screen, args, kwargs))
