function run() {
  var zoom;
  try { zoom = Application('zoom.us'); if (!zoom.running()) return ''; } catch (e) { return ''; }
  var proc = Application('System Events').processes.byName('zoom.us');
  return JSON.stringify(proc.menuBars[0].menuBarItems.byName('Meeting').menus[0].menuItems.name());
}