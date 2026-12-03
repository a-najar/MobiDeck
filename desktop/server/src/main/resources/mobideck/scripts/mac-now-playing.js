function run() {
  function info(name) {
    var app;
    try { app = Application(name); if (!app.running()) return null; } catch (e) { return null; }
    try {
      var state = String(app.playerState());
      if (state === 'stopped') return null;
      var t = app.currentTrack;
      var out = { app: name, playing: state === 'playing', title: String(t.name() || ''), artist: String(t.artist() || '') };
      if (name === 'Spotify') { try { out.artworkUrl = String(t.artworkUrl() || ''); } catch (e) {} }
      return out;
    } catch (e) { return null; }
  }
  var spotify = info('Spotify');
  var music = info('Music');
  var pick = spotify && spotify.playing ? spotify : music && music.playing ? music : spotify || music;
  return pick ? JSON.stringify(pick) : '';
}