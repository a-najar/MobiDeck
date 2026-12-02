ObjC.import('AppKit');
ObjC.import('CoreGraphics');
ObjC.import('ApplicationServices');
ObjC.bindFunction('CGEventKeyboardSetUnicodeString', ['void', ['void *', 'unsigned long', 'void *']]);
var UTF16LE = 0x94000100;
var MAX_UNITS = 16;
function post(keyCode, chunk) {
  [true, false].forEach(function (down) {
    var event = $.CGEventCreateKeyboardEvent($(), keyCode, down);
    $.CGEventSetFlags(event, 0); // never inherit a held modifier
    if (chunk) {
      var bytes = chunk.dataUsingEncoding(UTF16LE);
      $.CGEventKeyboardSetUnicodeString(event, Number(bytes.length) / 2, bytes.bytes);
    }
    $.CGEventPost(0, event);
  });
  $.NSThread.sleepForTimeInterval(0.004);
}
function run() {
  if (!$.AXIsProcessTrusted()) throw new Error('not allowed assistive access (-25211)');
  var text = $.NSProcessInfo.processInfo.environment.objectForKey('MD_TEXT');
  var length = Number(text.length); // the bridge hands numbers back as strings
  var start = 0, i = 0;
  function flush(end) { if (end > start) post(0, text.substringWithRange($.NSMakeRange(start, end - start))); }
  while (i < length) {
    var range = text.rangeOfComposedCharacterSequenceAtIndex(i);
    var end = Number(range.location) + Number(range.length);
    var ch = ObjC.unwrap(text.substringWithRange(range));
    if (ch === '\n' || ch === '\r' || ch === '\r\n' || ch === '\t') {
      flush(i);
      post(ch === '\t' ? 48 : 36);
      start = end;
    } else if (end - start > MAX_UNITS) {
      flush(i);
      start = i;
    }
    i = end;
  }
  flush(length);
  return 'ok';
}