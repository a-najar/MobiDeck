ObjC.import('AppKit');
ObjC.import('CoreGraphics');
ObjC.import('ApplicationServices');
function run() {
  if (!$.AXIsProcessTrusted()) throw new Error('not allowed assistive access (-25211)');
  var code = parseInt(ObjC.unwrap($.NSProcessInfo.processInfo.environment.objectForKey('MD_MEDIA_KEY')), 10);
  if (!(code >= 0 && code < 32)) throw new Error('bad MD_MEDIA_KEY');
  [true, false].forEach(function (down) {
    var event = $.NSEvent.otherEventWithTypeLocationModifierFlagsTimestampWindowNumberContextSubtypeData1Data2(
      14, $.NSMakePoint(0, 0), down ? 0xa00 : 0xb00, 0, 0, $(), 8, (code << 16) | ((down ? 0xa : 0xb) << 8), -1);
    $.CGEventPost(0, event.CGEvent);
  });
  return 'ok';
}