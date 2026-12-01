// v1.4 remote input on macOS: ONE long-lived `osascript -l JavaScript` process that reads commands
// (see commands.ts) on stdin and posts CGEvents. Spawning osascript per pointer move would cost
// ~100 ms each; a persistent helper answers in well under a millisecond and keeps events in order.
//
// The script is a constant. With MD_INPUT_DRY_RUN=1 it builds every event exactly as it would and
// then does NOT post it, replying "ok dry <what>" instead — the only way it is ever run during
// development and in checks.

import type { SpawnSpec } from './helper-process.ts';

const OSASCRIPT = '/usr/bin/osascript';

export const MAC_INPUT_HELPER_JXA = `ObjC.import('Foundation');
ObjC.import('AppKit');
ObjC.import('CoreGraphics');
ObjC.import('ApplicationServices');
ObjC.bindFunction('CGEventKeyboardSetUnicodeString', ['void', ['void *', 'unsigned long', 'void *']]);
var env = $.NSProcessInfo.processInfo.environment;
var DRY = ObjC.unwrap(env.objectForKey('MD_INPUT_DRY_RUN')) === '1';
var UTF16LE = 0x94000100;
var MAX_UNITS = 16;
var BUTTONS = { l: { cg: 0, down: 1, up: 2, drag: 6 }, r: { cg: 1, down: 3, up: 4, drag: 7 }, m: { cg: 2, down: 25, up: 26, drag: 27 } };
var held = {};
var lastDown = { button: '', at: 0, x: 0, y: 0, count: 0 };
var trustedUntil = 0;
var bounds = null, boundsAt = 0;
var posted = [];
function post(event, what) {
  if (DRY) { posted.push(what); return; }
  $.CGEventPost(0, event);
}
function trusted() {
  if (DRY) return true;
  var now = Date.now();
  if (now < trustedUntil) return true;
  if (!$.AXIsProcessTrusted()) return false;
  trustedUntil = now + 1000;
  return true;
}
function screenBounds() {
  var now = Date.now();
  if (bounds && now - boundsAt < 2000) return bounds;
  var screens = $.NSScreen.screens;
  var count = Number(screens.count);
  if (count === 0) return null;
  var primaryHeight = Number(screens.objectAtIndex(0).frame.size.height);
  var b = { minX: Infinity, minY: Infinity, maxX: -Infinity, maxY: -Infinity };
  for (var i = 0; i < count; i++) {
    var f = screens.objectAtIndex(i).frame;
    var x = Number(f.origin.x), w = Number(f.size.width), h = Number(f.size.height);
    var top = primaryHeight - (Number(f.origin.y) + h);
    b.minX = Math.min(b.minX, x); b.maxX = Math.max(b.maxX, x + w - 1);
    b.minY = Math.min(b.minY, top); b.maxY = Math.max(b.maxY, top + h - 1);
  }
  bounds = b; boundsAt = now;
  return b;
}
function cursor() {
  var p = $.CGEventGetLocation($.CGEventCreate($()));
  return { x: Number(p.x), y: Number(p.y) };
}
function heldButton() {
  for (var k in held) if (held[k]) return k;
  return '';
}
function move(dx, dy) {
  var p = cursor();
  var b = screenBounds();
  var x = p.x + dx, y = p.y + dy;
  if (b) { x = Math.min(b.maxX, Math.max(b.minX, x)); y = Math.min(b.maxY, Math.max(b.minY, y)); }
  var drag = heldButton();
  var type = drag ? BUTTONS[drag].drag : 5;
  var event = $.CGEventCreateMouseEvent($(), type, $.CGPointMake(x, y), drag ? BUTTONS[drag].cg : 0);
  $.CGEventSetIntegerValueField(event, 4, dx); // kCGMouseEventDeltaX
  $.CGEventSetIntegerValueField(event, 5, dy); // kCGMouseEventDeltaY
  post(event, 'move type=' + type + ' x=' + Math.round(x) + ' y=' + Math.round(y));
}
function scroll(dx, dy) {
  // A pixel-precise (continuous) wheel event. Positive axis 1 scrolls up, so negate: on the wire
  // dy > 0 means "towards the end of the document".
  var event = $.CGEventCreate($());
  $.CGEventSetType(event, 22); // kCGEventScrollWheel
  $.CGEventSetIntegerValueField(event, 88, 1); // kCGScrollWheelEventIsContinuous
  // Line deltas first: setting them rescales the point deltas, which must win.
  $.CGEventSetIntegerValueField(event, 11, -Math.round(dy / 10)); // kCGScrollWheelEventDeltaAxis1 (lines)
  $.CGEventSetIntegerValueField(event, 12, -Math.round(dx / 10)); // kCGScrollWheelEventDeltaAxis2
  $.CGEventSetIntegerValueField(event, 96, -dy); // kCGScrollWheelEventPointDeltaAxis1
  $.CGEventSetIntegerValueField(event, 97, -dx); // kCGScrollWheelEventPointDeltaAxis2
  post(event, 'scroll axis1=' + Number($.CGEventGetIntegerValueField(event, 96)) + ' axis2=' + Number($.CGEventGetIntegerValueField(event, 97)));
}
function button(letter, down) {
  var spec = BUTTONS[letter];
  if (!spec) return 'err bad button';
  var p = cursor();
  var now = Date.now();
  if (down) {
    var interval = Number($.NSEvent.doubleClickInterval) * 1000;
    var near = Math.abs(p.x - lastDown.x) < 5 && Math.abs(p.y - lastDown.y) < 5;
    var count = lastDown.button === letter && now - lastDown.at <= interval && near ? Math.min(lastDown.count + 1, 3) : 1;
    lastDown = { button: letter, at: now, x: p.x, y: p.y, count: count };
  }
  var event = $.CGEventCreateMouseEvent($(), down ? spec.down : spec.up, $.CGPointMake(p.x, p.y), spec.cg);
  $.CGEventSetIntegerValueField(event, 1, lastDown.button === letter ? lastDown.count : 1); // kCGMouseEventClickState
  held[letter] = down;
  post(event, 'button type=' + (down ? spec.down : spec.up) + ' clicks=' + Number($.CGEventGetIntegerValueField(event, 1)));
  return 'ok';
}
function keyPress(code, flags, chunk) {
  [true, false].forEach(function (down) {
    var event = $.CGEventCreateKeyboardEvent($(), code, down);
    $.CGEventSetFlags(event, flags);
    if (chunk) {
      var bytes = chunk.dataUsingEncoding(UTF16LE);
      $.CGEventKeyboardSetUnicodeString(event, Number(bytes.length) / 2, bytes.bytes);
    }
    post(event, 'key code=' + code + ' flags=' + flags + ' down=' + down + (chunk ? ' text' : ''));
  });
}
function typeText(text) {
  var length = Number(text.length);
  var start = 0, i = 0;
  function flush(end) { if (end > start) keyPress(0, 0, text.substringWithRange($.NSMakeRange(start, end - start))); }
  while (i < length) {
    var range = text.rangeOfComposedCharacterSequenceAtIndex(i);
    var end = Number(range.location) + Number(range.length);
    var ch = ObjC.unwrap(text.substringWithRange(range));
    if (ch === '\\n' || ch === '\\r' || ch === '\\r\\n' || ch === '\\t') {
      flush(i);
      keyPress(ch === '\\t' ? 48 : 36, 0, null);
      start = end;
    } else if (end - start > MAX_UNITS) {
      flush(i);
      start = i;
    }
    i = end;
  }
  flush(length);
}
function int(s) {
  var n = parseInt(s, 10);
  if (!(n >= -100000 && n <= 100000)) throw new Error('bad number');
  return n;
}
function flagsOf(s) {
  var n = parseInt(s, 10);
  if (!(n >= 0 && n <= 0xffffff)) throw new Error('bad flags');
  return n;
}
function handle(line) {
  var parts = line.split(' ');
  var op = parts[0];
  if (op === 'p') return DRY ? 'ok dry' : 'ok';
  if (!trusted()) return 'ax';
  posted = [];
  if (op === 'm') move(int(parts[1]), int(parts[2]));
  else if (op === 's') scroll(int(parts[1]), int(parts[2]));
  else if (op === 'b') { var r = button(parts[1], parts[2] === 'd'); if (r !== 'ok') return r; }
  else if (op === 'k') keyPress(int(parts[1]), flagsOf(parts[2]), null);
  else if (op === 't') {
    var data = $.NSData.alloc.initWithBase64EncodedStringOptions(parts[1] || '', 0);
    if (!data || data.isNil()) return 'err bad text';
    typeText($.NSString.alloc.initWithDataEncoding(data, $.NSUTF8StringEncoding));
  } else return 'err unknown command';
  return DRY ? 'ok dry ' + posted.join('; ') : 'ok';
}
function run() {
  var stdin = $.NSFileHandle.fileHandleWithStandardInput;
  var stdout = $.NSFileHandle.fileHandleWithStandardOutput;
  var buffer = '';
  while (true) {
    var data = stdin.availableData;
    if (Number(data.length) === 0) break;
    buffer += ObjC.unwrap($.NSString.alloc.initWithDataEncoding(data, $.NSUTF8StringEncoding));
    var nl;
    while ((nl = buffer.indexOf('\\n')) >= 0) {
      var line = buffer.slice(0, nl);
      buffer = buffer.slice(nl + 1);
      var reply;
      try { reply = handle(line); } catch (e) { reply = 'err ' + String(e.message || e).replace(/[\\r\\n]+/g, ' '); }
      stdout.writeData($(reply + '\\n').dataUsingEncoding($.NSUTF8StringEncoding));
    }
  }
  // stdin closed (MobiDeck quit or remote input was switched off): let go of any held button.
  for (var k in held) if (held[k]) button(k, false);
  return '';
}`;

export function macInputHelperSpawn(options: { dryRun?: boolean } = {}): SpawnSpec {
  return {
    file: OSASCRIPT,
    args: ['-l', 'JavaScript', '-e', MAC_INPUT_HELPER_JXA],
    env: options.dryRun ? { MD_INPUT_DRY_RUN: '1' } : {},
  };
}
