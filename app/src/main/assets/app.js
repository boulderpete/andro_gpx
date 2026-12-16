(() => {
  const bridge = window.AndroidBridge || null;

  let currentState = null;
  let remoteTrackers = [];
  let selectedColor = '#ff5a1f';
  let formInitialized = false;
  let activeTab = 'tabCockpit';
  let autoFollow = true;

  // DOM References
  const simCheckbox = document.getElementById('simCheckbox');
  const serviceBadge = document.getElementById('serviceBadge');
  const serviceBadgeText = document.getElementById('serviceBadgeText');

  const standbyPill = document.getElementById('standbyPill');
  const standbyDesc = document.getElementById('standbyDesc');
  const btnBatteryOpt = document.getElementById('btnBatteryOpt');
  const btnBgLocation = document.getElementById('btnBgLocation');

  const btnStartPause = document.getElementById('btnStartPause');
  const startIcon = document.getElementById('startIcon');
  const startText = document.getElementById('startText');
  const gpsStatusLabel = document.getElementById('gpsStatusLabel');
  const countdownLabel = document.getElementById('countdownLabel');
  const progressFill = document.getElementById('progressFill');
  const syncStatusLabel = document.getElementById('syncStatusLabel');
  const errorAlert = document.getElementById('errorAlert');

  const valDist = document.getElementById('valDist');
  const valSpeed = document.getElementById('valSpeed');
  const valEle = document.getElementById('valEle');
  const valPts = document.getElementById('valPts');

  const inputName = document.getElementById('inputName');
  const inputBib = document.getElementById('inputBib');
  const inputServerUrl = document.getElementById('inputServerUrl');
  const colorSwatches = document.getElementById('colorSwatches');
  const btnSaveProfile = document.getElementById('btnSaveProfile');
  const btnOpenWeb = document.getElementById('btnOpenWeb');

  const btnSaveDownloads = document.getElementById('btnSaveDownloads');
  const btnSaveDownloads2 = document.getElementById('btnSaveDownloads2');
  const btnShareGpx = document.getElementById('btnShareGpx');
  const btnShareGpx2 = document.getElementById('btnShareGpx2');
  const btnResetTrack = document.getElementById('btnResetTrack');
  const btnCenterMe = document.getElementById('btnCenterMe');

  const gpxFileTitle = document.getElementById('gpxFileTitle');
  const gpxXmlBox = document.getElementById('gpxXmlBox');
  const offlineCanvas = document.getElementById('offlineCanvas');

  // --- Map Setup (Leaflet with graceful offline fallback) ---
  let map = null;
  let tileLayers = {};
  let myPolyline = null;
  let myMarker = null;
  const remoteLayers = new Map();

  function initMapIfPossible() {
    if (map) return;
    if (typeof window.L === 'undefined') {
      document.getElementById('map').classList.add('hidden');
      offlineCanvas.classList.remove('hidden');
      return;
    }

    offlineCanvas.classList.add('hidden');
    document.getElementById('map').classList.remove('hidden');

    map = L.map('map', { zoomControl: false }).setView([50.1109, 8.6821], 13);
    L.control.zoom({ position: 'bottomright' }).addTo(map);

    tileLayers = {
      street: L.tileLayer('https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png', {
        maxZoom: 19,
        attribution: '&copy; OSM'
      }),
      topo: L.tileLayer('https://{s}.tile.opentopomap.org/{z}/{x}/{y}.png', {
        maxZoom: 17,
        attribution: '&copy; OpenTopoMap'
      }),
      sat: L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}', {
        maxZoom: 18,
        attribution: '&copy; Esri'
      })
    };
    tileLayers.street.addTo(map);

    map.on('dragstart', () => {
      autoFollow = false;
    });
  }

  document.querySelectorAll('.layer-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      document.querySelectorAll('.layer-btn').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');
      if (!map) return;
      Object.values(tileLayers).forEach((l) => map.removeLayer(l));
      const target = tileLayers[btn.dataset.layer];
      if (target) target.addTo(map);
    });
  });

  btnCenterMe.addEventListener('click', () => {
    autoFollow = true;
    if (map && currentState && currentState.points && currentState.points.length > 0) {
      const last = currentState.points[currentState.points.length - 1];
      map.flyTo([last.lat, last.lon], Math.max(map.getZoom(), 16), { duration: 0.5 });
    }
  });

  // --- Bottom Tab Navigation ---
  document.querySelectorAll('.nav-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      activeTab = btn.dataset.target;
      document.querySelectorAll('.nav-btn').forEach((b) => b.classList.remove('active'));
      document.querySelectorAll('.tab-view').forEach((v) => v.classList.remove('active'));
      btn.classList.add('active');
      document.getElementById(activeTab).classList.add('active');

      if (activeTab === 'tabMap') {
        initMapIfPossible();
        setTimeout(() => {
          if (map) map.invalidateSize();
          renderMap();
        }, 60);
        if (bridge) bridge.refreshRemoteTrackers();
      } else if (activeTab === 'tabGpx') {
        refreshGpxPreview();
      }
    });
  });

  // --- Form & Profile Controls ---
  colorSwatches.querySelectorAll('.swatch').forEach((sw) => {
    sw.addEventListener('click', () => {
      selectedColor = sw.dataset.color;
      colorSwatches.querySelectorAll('.swatch').forEach((s) => {
        s.classList.toggle('selected', s.dataset.color === selectedColor);
      });
    });
  });

  function collectProfileInputs() {
    const name = inputName.value.trim() || 'Lukas';
    if (!inputName.value.trim()) inputName.value = name;
    return {
      name,
      bib: inputBib.value.trim(),
      color: selectedColor,
      serverUrl: inputServerUrl.value.trim(),
      simMode: simCheckbox.checked
    };
  }

  btnSaveProfile.addEventListener('click', () => {
    if (!bridge) return;
    const p = collectProfileInputs();
    const updated = bridge.saveProfile(p.name, p.bib, p.color, p.serverUrl, p.simMode);
    applyState(JSON.parse(updated));
    btnSaveProfile.textContent = '✓ Gespeichert';
    setTimeout(() => {
      btnSaveProfile.textContent = 'Einstellungen speichern';
    }, 1400);
  });

  simCheckbox.addEventListener('change', () => {
    if (!bridge) return;
    const p = collectProfileInputs();
    const updated = bridge.saveProfile(p.name, p.bib, p.color, p.serverUrl, p.simMode);
    applyState(JSON.parse(updated));
  });

  btnOpenWeb.addEventListener('click', () => {
    if (!bridge) return;
    const p = collectProfileInputs();
    bridge.saveProfile(p.name, p.bib, p.color, p.serverUrl, p.simMode);
    bridge.openWebsiteInBrowser();
  });

  // --- Standby Protection Buttons ---
  btnBatteryOpt.addEventListener('click', () => {
    if (bridge) bridge.requestIgnoreBatteryOptimizations();
  });

  btnBgLocation.addEventListener('click', () => {
    if (bridge) bridge.requestBackgroundLocation();
  });

  // --- Start / Pause / GPX Export ---
  btnStartPause.addEventListener('click', () => {
    if (!bridge) return;
    if (currentState && currentState.isRecording) {
      bridge.pauseTracking();
    } else {
      const p = collectProfileInputs();
      autoFollow = true;
      bridge.startTracking(p.name, p.bib, p.color, p.serverUrl, p.simMode);
    }
  });

  function handleSaveDownloads() {
    if (bridge) bridge.saveGpxToDownloads();
  }

  function handleShareGpx() {
    if (bridge) bridge.shareGpxFile();
  }

  btnSaveDownloads.addEventListener('click', handleSaveDownloads);
  btnSaveDownloads2.addEventListener('click', handleSaveDownloads);
  btnShareGpx.addEventListener('click', handleShareGpx);
  btnShareGpx2.addEventListener('click', handleShareGpx);

  btnResetTrack.addEventListener('click', () => {
    if (!bridge) return;
    if (confirm('Aktuellen GPX-Track auf Smartphone & Website wirklich zurücksetzen?')) {
      bridge.resetTrack();
    }
  });

  // --- State Sync from Native Android Service ---
  function applyState(state) {
    if (!state) return;
    currentState = state;

    if (!formInitialized && state.config) {
      formInitialized = true;
      inputName.value = state.config.name || '';
      inputBib.value = state.config.bib || '';
      inputServerUrl.value = state.config.serverUrl || '';
      selectedColor = state.config.color || '#ff5a1f';
      simCheckbox.checked = Boolean(state.config.simMode);
      colorSwatches.querySelectorAll('.swatch').forEach((s) => {
        s.classList.toggle('selected', s.dataset.color === selectedColor);
      });
    }

    // Service badge & Start button
    if (state.isRecording) {
      serviceBadge.classList.remove('idle');
      serviceBadge.classList.add('live');
      serviceBadgeText.textContent = 'STANDBY AKTIV';
      btnStartPause.classList.add('recording');
      startIcon.textContent = '⏸';
      startText.textContent = 'TRACKING PAUSIEREN';
    } else {
      serviceBadge.classList.remove('live');
      serviceBadge.classList.add('idle');
      serviceBadgeText.textContent = 'BEREIT';
      btnStartPause.classList.remove('recording');
      startIcon.textContent = '▶';
      startText.textContent = 'TRACKING STARTEN';
    }

    // Standby Permissions Card
    if (state.permissions) {
      const batOk = Boolean(state.permissions.batteryOptimizationIgnored);
      const bgOk = Boolean(state.permissions.backgroundLocation);

      if (batOk) {
        btnBatteryOpt.textContent = '✓ Akku-Freigabe aktiv';
        btnBatteryOpt.className = 'btn btn-done btn-sm';
      } else {
        btnBatteryOpt.textContent = '⚡ Akku-Optimierung ausschalten';
        btnBatteryOpt.className = 'btn btn-amber btn-sm';
      }

      if (!state.permissions.needsBgPermissionOption) {
        btnBgLocation.classList.add('hidden');
      } else if (bgOk) {
        btnBgLocation.textContent = '✓ Hintergrund-GPS aktiv';
        btnBgLocation.className = 'btn btn-done btn-sm';
      } else {
        btnBgLocation.textContent = '📍 Standort „Immer zulassen“';
        btnBgLocation.className = 'btn btn-secondary btn-sm';
      }

      if (batOk && bgOk) {
        standbyPill.textContent = 'OPTIMAL';
        standbyPill.className = 'pill ok';
        standbyDesc.textContent = 'Voller Standby-Schutz aktiv: Du kannst das Smartphone-Display jederzeit ausschalten.';
      } else if (batOk) {
        standbyPill.textContent = 'BEREIT';
        standbyPill.className = 'pill ok';
        standbyDesc.textContent = 'Akku-Optimierung ist aus. Für maximale Stabilität optional noch Standort „Immer zulassen“ wählen.';
      } else {
        standbyPill.textContent = 'EMPFOHLEN';
        standbyPill.className = 'pill warn';
      }
    }

    // 10s Progress & Sync
    gpsStatusLabel.textContent = state.gpsStatus || 'GPS bereit';
    syncStatusLabel.textContent = state.syncStatus || 'Lokal gespeichert';

    const remMs = typeof state.nextRecordInMs === 'number' ? state.nextRecordInMs : 10000;
    if (state.isRecording) {
      const pct = Math.min(100, Math.max(0, ((10000 - remMs) / 10000) * 100));
      progressFill.style.width = `${pct.toFixed(0)}%`;
      countdownLabel.textContent = `${Math.ceil(remMs / 1000)}s`;
    } else {
      progressFill.style.width = '0%';
      countdownLabel.textContent = '10s';
    }

    if (state.lastError) {
      errorAlert.textContent = state.lastError;
      errorAlert.classList.remove('hidden');
    } else {
      errorAlert.classList.add('hidden');
    }

    // Stats
    if (state.stats) {
      valDist.innerHTML = `${Number(state.stats.distanceKm || 0).toFixed(2)} <small>km</small>`;
      valSpeed.innerHTML = `${Number(state.stats.currentSpeedKmh || 0).toFixed(1)} <small>km/h</small>`;
      valEle.innerHTML = state.stats.currentEleM !== null && state.stats.currentEleM !== undefined
        ? `${Math.round(state.stats.currentEleM)} <small>m</small>`
        : `-- <small>m</small>`;
      valPts.textContent = String(state.stats.pointCount || 0);
      gpxFileTitle.textContent = state.stats.gpxFileName || 'LiveTrack.gpx';
    }

    if (activeTab === 'tabMap') {
      renderMap();
    } else if (activeTab === 'tabGpx') {
      refreshGpxPreview();
    }
  }

  function refreshGpxPreview() {
    if (!bridge) return;
    const xml = bridge.getGpxXml();
    if (xml.length > 18000) {
      gpxXmlBox.textContent = xml.slice(0, 1200) +
        '\n  <!-- ... mittlere Wegpunkte gekuerzt in Vorschau (Export-Datei ist 100% vollstaendig!) ... -->\n' +
        xml.slice(-14000);
    } else {
      gpxXmlBox.textContent = xml;
    }
  }

  function makePinIcon(name, bib, color) {
    const tag = bib ? `#${escapeHtml(bib)}` : escapeHtml((name || 'T').slice(0, 2).toUpperCase());
    return L.divIcon({
      className: 'pin-icon',
      html: `
        <div class="runner-pin-wrap">
          <div class="runner-label">${escapeHtml(name || 'Teilnehmer')}</div>
          <div class="runner-pin" style="background:${color}">${tag}</div>
        </div>
      `,
      iconSize: [30, 30],
      iconAnchor: [15, 15]
    });
  }

  function renderMap() {
    if (!currentState) return;
    initMapIfPossible();

    const pts = currentState.points || [];
    if (!map) {
      renderOfflineCanvas(pts);
      return;
    }

    const color = (currentState.config && currentState.config.color) || '#ff5a1f';
    const name = (currentState.config && currentState.config.name) || 'Ich';
    const bib = (currentState.config && currentState.config.bib) || '';

    if (pts.length > 0) {
      const latLngs = pts.map((p) => [p.lat, p.lon]);
      const last = pts[pts.length - 1];

      if (!myPolyline) {
        myPolyline = L.polyline(latLngs, { color, weight: 4.5, opacity: 0.95 }).addTo(map);
      } else {
        myPolyline.setLatLngs(latLngs);
        myPolyline.setStyle({ color });
      }

      if (!myMarker) {
        myMarker = L.marker([last.lat, last.lon], {
          icon: makePinIcon(name, bib, color)
        }).addTo(map);
      } else {
        myMarker.setLatLng([last.lat, last.lon]);
        myMarker.setIcon(makePinIcon(name, bib, color));
      }

      if (autoFollow) {
        map.panTo([last.lat, last.lon], { animate: true });
      }
    } else {
      if (myPolyline) {
        map.removeLayer(myPolyline);
        myPolyline = null;
      }
      if (myMarker) {
        map.removeLayer(myMarker);
        myMarker = null;
      }
    }

    // Render other live participants from Render.com server
    const myRemoteId = currentState.config ? currentState.config.trackerId : '';
    const activeIds = new Set();

    remoteTrackers.forEach((rt) => {
      if (!rt || !rt.id || rt.id === myRemoteId) return;
      if (!Array.isArray(rt.points) || rt.points.length === 0) return;

      activeIds.add(rt.id);
      const latLngs = rt.points.map((p) => [p.lat, p.lon]);
      const last = rt.points[rt.points.length - 1];
      const rColor = rt.color || '#06b6d4';

      let entry = remoteLayers.get(rt.id);
      if (!entry) {
        const line = L.polyline(latLngs, { color: rColor, weight: 3.5, opacity: 0.85 }).addTo(map);
        const marker = L.marker([last.lat, last.lon], {
          icon: makePinIcon(rt.name, rt.bib, rColor)
        }).addTo(map);
        entry = { line, marker };
        remoteLayers.set(rt.id, entry);
      } else {
        entry.line.setLatLngs(latLngs);
        entry.marker.setLatLng([last.lat, last.lon]);
      }
    });

    remoteLayers.forEach((entry, id) => {
      if (!activeIds.has(id)) {
        map.removeLayer(entry.line);
        map.removeLayer(entry.marker);
        remoteLayers.delete(id);
      }
    });
  }

  function renderOfflineCanvas(pts) {
    const ctx = offlineCanvas.getContext('2d');
    const w = offlineCanvas.width = offlineCanvas.clientWidth || 360;
    const h = offlineCanvas.height = offlineCanvas.clientHeight || 480;
    ctx.fillStyle = '#0f172a';
    ctx.fillRect(0, 0, w, h);

    ctx.fillStyle = '#94a3b8';
    ctx.font = '13px sans-serif';
    ctx.textAlign = 'center';

    if (!pts || pts.length === 0) {
      ctx.fillText('Offline-Kartenansicht (noch keine GPS-Punkte)', w / 2, h / 2);
      return;
    }

    let minLat = pts[0].lat, maxLat = pts[0].lat;
    let minLon = pts[0].lon, maxLon = pts[0].lon;
    pts.forEach((p) => {
      if (p.lat < minLat) minLat = p.lat;
      if (p.lat > maxLat) maxLat = p.lat;
      if (p.lon < minLon) minLon = p.lon;
      if (p.lon > maxLon) maxLon = p.lon;
    });

    const pad = 40;
    const dLat = Math.max(maxLat - minLat, 0.0005);
    const dLon = Math.max(maxLon - minLon, 0.0005);

    ctx.strokeStyle = (currentState.config && currentState.config.color) || '#ff5a1f';
    ctx.lineWidth = 3.5;
    ctx.beginPath();
    pts.forEach((p, idx) => {
      const x = pad + ((p.lon - minLon) / dLon) * (w - pad * 2);
      const y = h - pad - ((p.lat - minLat) / dLat) * (h - pad * 2);
      if (idx === 0) ctx.moveTo(x, y);
      else ctx.lineTo(x, y);
    });
    ctx.stroke();

    const last = pts[pts.length - 1];
    ctx.fillText(`Aktuell: ${last.lat.toFixed(5)}, ${last.lon.toFixed(5)} (${pts.length} Pkt.)`, w / 2, 26);
  }

  // Called by MainActivity every 500ms while display is on
  window.onNativeTick = () => {
    if (!bridge) return;
    try {
      const raw = bridge.getStateJson();
      applyState(JSON.parse(raw));
    } catch (_) {}
  };

  window.onRemoteTrackersUpdated = () => {
    if (!bridge) return;
    try {
      remoteTrackers = JSON.parse(bridge.getRemoteTrackersJson());
      if (activeTab === 'tabMap') renderMap();
    } catch (_) {}
  };

  // Periodically refresh other participants when map tab is open
  setInterval(() => {
    if (bridge && activeTab === 'tabMap') {
      bridge.refreshRemoteTrackers();
    }
  }, 10000);

  function escapeHtml(s) {
    return String(s || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  // Initial load
  if (bridge) {
    window.onNativeTick();
  }
})();
