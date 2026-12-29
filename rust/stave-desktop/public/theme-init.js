(function () {
  var meta = document.querySelector('meta[name="color-scheme"]');
  if (meta) {
    try {
      var stored = localStorage.getItem('stave-color-scheme');
      meta.setAttribute('content', stored === 'light' || stored === 'dark' ? stored : 'light dark');
    } catch (_err) {
      meta.setAttribute('content', 'light dark');
    }
  }

  try {
    var storedLocale = localStorage.getItem('stave-locale');
    var resolvedLocale = 'en';
    if (storedLocale === 'it' || storedLocale === 'en') {
      resolvedLocale = storedLocale;
    } else {
      var navLang =
        (navigator.languages && navigator.languages.length > 0 && navigator.languages[0]) ||
        navigator.language ||
        '';
      var normalized = String(navLang).trim().toLowerCase();
      if (normalized === 'it' || normalized.indexOf('it-') === 0 || normalized.indexOf('it_') === 0) {
        resolvedLocale = 'it';
      }
    }
    document.documentElement.lang = resolvedLocale;
  } catch (_err2) {
    document.documentElement.lang = 'en';
  }
})();
