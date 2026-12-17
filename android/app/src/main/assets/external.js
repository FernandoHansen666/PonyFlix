// Injetado pelo app Android nas páginas de episódio do site externo (player video-react).
// Expõe window.__pony para o app controlar o vídeo pelo controle remoto.
(function () {
  if (window.__pony) return;

  function video() {
    return document.querySelector(".video-react video") || document.querySelector("video");
  }
  function select() {
    return document.querySelector(".video-react select") || document.querySelector("select");
  }

  // Maior número no rótulo (1080p > 720p...); sem número, palavras comuns.
  function rank(o) {
    var s = (o.text || "") + " " + (o.value || "");
    var m = s.match(/(\d{3,4})\s*p?/i);
    if (m) return +m[1];
    if (/4k|uhd/i.test(s)) return 2160;
    if (/fhd|full\s*hd/i.test(s)) return 1080;
    if (/\bhd\b/i.test(s)) return 720;
    if (/\bsd\b/i.test(s)) return 480;
    return 0;
  }

  // Troca a qualidade no <select> do player (React: setter nativo + change).
  function setQuality(value) {
    var sel = select();
    if (!sel || sel.value === value) return;
    var setter = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, "value").set;
    setter.call(sel, value);
    sel.dispatchEvent(new Event("change", { bubbles: true }));
  }

  // Vídeo ocupando a tela inteira (projetor), sem depender do fullscreen do player.
  var css = document.createElement("style");
  css.textContent =
    "html.pony-fill,html.pony-fill body{overflow:hidden!important;background:#000!important}" +
    "html.pony-fill .video-react{position:fixed!important;left:0!important;top:0!important;" +
    "width:100vw!important;height:100vh!important;padding:0!important;margin:0!important;" +
    "z-index:2147483646!important;background:#000!important}" +
    "html.pony-fill .video-react video{width:100%!important;height:100%!important;object-fit:contain!important}" +
    "html.pony-fill iframe{position:fixed!important;left:0!important;top:0!important;" +
    "width:100vw!important;height:100vh!important;z-index:2147483646!important}";
  (document.head || document.documentElement).appendChild(css);

  window.__pony = {
    fill: function (on) { document.documentElement.classList.toggle("pony-fill", !!on); return true; },
    hasVideo: function () { return !!video(); },
    toggle: function () {
      var v = video();
      if (!v) return null;
      if (v.paused) v.play(); else v.pause();
      return this.info();
    },
    seek: function (d) {
      var v = video();
      if (!v) return null;
      var t = v.currentTime + d;
      if (isFinite(v.duration)) t = Math.min(t, v.duration - 1);
      v.currentTime = Math.max(0, t);
      return this.info();
    },
    info: function () {
      var v = video();
      if (!v) return null;
      var sel = select();
      return { cur: v.currentTime || 0, dur: isFinite(v.duration) ? v.duration : 0,
               paused: v.paused, quality: sel && sel.selectedOptions[0] ? sel.selectedOptions[0].text : "" };
    },
    qualities: function () {
      var sel = select();
      if (!sel) return [];
      return Array.prototype.map.call(sel.options, function (o) {
        return { label: o.text, value: o.value, selected: o.value === sel.value };
      });
    },
    setQuality: function (value) { setQuality(value); return true; }
  };

  // Ao aparecer o player: maior qualidade e avisa o app que há vídeo controlável.
  var tries = 0;
  var timer = setInterval(function () {
    tries++;
    var sel = select();
    if (sel && sel.options.length) {
      var best = null, bv = 0;
      for (var i = 0; i < sel.options.length; i++) {
        var r = rank(sel.options[i]);
        if (r > bv) { bv = r; best = sel.options[i]; }
      }
      if (best) setQuality(best.value);
    }
    if (video()) {
      clearInterval(timer);
      try { window.PonyApp && window.PonyApp.setPlayer(true); } catch (e) {}
    }
    if (tries > 60) clearInterval(timer);   // ~30 s
  }, 500);
})();
