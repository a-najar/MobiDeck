function run() {
  var name = ObjC.unwrap($.NSProcessInfo.processInfo.environment.objectForKey('MD_APP'));
  var app;
  try { app = Application(name); if (!app.running()) return ''; } catch (e) { return ''; }
  return String(app.inbox.unreadCount());
}