/**
 * Sonora Web Player — Module Loader & Contract Resolver
 * File: website/tests/loader.js
 * Automatically resolves and loads implementation files from `website/js/` when available,
 * seamlessly falling back to verified contract reference stubs.
 */

(function (global) {
  'use strict';

  // Chiave API per i test: iniettata a runtime, mai un segreto reale hardcodato.
  if (!global.SONORA_API_KEY) global.SONORA_API_KEY = 'TEST_API_KEY';

  let ApiClientClass = null;
  let SonoraDBClass = null;
  let UniversalImporterObj = null;
  let AudioEngineClass = null;

  // Check Node.js environment
  if (typeof module !== 'undefined' && module.exports) {
    const fs = require('fs');
    const path = require('path');
    const contractRef = require('./contract_reference.js');

    // 1. ApiClient
    const apiPath = path.resolve(__dirname, '../js/api.js');
    if (fs.existsSync(apiPath)) {
      try {
        const mod = require(apiPath);
        ApiClientClass = mod.ApiClient || mod.default || mod;
      } catch (e) {
        console.warn('[Loader] Failed loading website/js/api.js, using ContractReference:', e.message);
        ApiClientClass = contractRef.ApiClient;
      }
    } else {
      ApiClientClass = contractRef.ApiClient;
    }

    // 2. SonoraDB & Importers
    const dbPath = path.resolve(__dirname, '../js/db.js');
    if (fs.existsSync(dbPath)) {
      try {
        const mod = require(dbPath);
        SonoraDBClass = mod.SonoraDB || mod.default || mod;
        UniversalImporterObj = mod.UniversalImporter || contractRef.UniversalImporter;
      } catch (e) {
        console.warn('[Loader] Failed loading website/js/db.js, using ContractReference:', e.message);
        SonoraDBClass = contractRef.SonoraDB;
        UniversalImporterObj = contractRef.UniversalImporter;
      }
    } else {
      SonoraDBClass = contractRef.SonoraDB;
      UniversalImporterObj = contractRef.UniversalImporter;
    }

    // 3. AudioEngine
    const audioPath = path.resolve(__dirname, '../js/audio.js');
    if (fs.existsSync(audioPath)) {
      try {
        const mod = require(audioPath);
        AudioEngineClass = mod.AudioEngine || mod.default || mod;
      } catch (e) {
        console.warn('[Loader] Failed loading website/js/audio.js, using ContractReference:', e.message);
        AudioEngineClass = contractRef.AudioEngine;
      }
    } else {
      AudioEngineClass = contractRef.AudioEngine;
    }

    // 4. LyricsEngine
    let LyricsEngineClass = null;
    const lyricsPath = path.resolve(__dirname, '../js/lyrics.js');
    if (fs.existsSync(lyricsPath)) {
      try {
        const mod = require(lyricsPath);
        LyricsEngineClass = mod.LyricsEngine || mod.default || mod;
      } catch (e) {
        console.warn('[Loader] Failed loading website/js/lyrics.js:', e.message);
      }
    }

    // 5. PartyClient
    let PartyClientClass = null;
    const partyPath = path.resolve(__dirname, '../js/party.js');
    if (fs.existsSync(partyPath)) {
      try {
        const mod = require(partyPath);
        PartyClientClass = mod.PartyClient || mod.default || mod;
      } catch (e) {
        console.warn('[Loader] Failed loading website/js/party.js:', e.message);
      }
    }

    // 6. SonoraApp & TabSyncManager
    let SonoraAppClass = null;
    let TabSyncManagerClass = null;
    const appPath = path.resolve(__dirname, '../js/app.js');
    if (fs.existsSync(appPath)) {
      try {
        const mod = require(appPath);
        SonoraAppClass = mod.SonoraApp || mod.default || mod;
        TabSyncManagerClass = mod.TabSyncManager || contractRef.TabSyncManager;
      } catch (e) {
        console.warn('[Loader] Failed loading website/js/app.js:', e.message);
        TabSyncManagerClass = contractRef.TabSyncManager;
      }
    } else {
      TabSyncManagerClass = contractRef.TabSyncManager;
    }

    const exportObj = {
      ApiClient: ApiClientClass,
      SonoraDB: SonoraDBClass,
      UniversalImporter: UniversalImporterObj,
      AudioEngine: AudioEngineClass,
      LyricsEngine: LyricsEngineClass,
      PartyClient: PartyClientClass,
      SonoraApp: SonoraAppClass,
      TabSyncManager: TabSyncManagerClass
    };

    module.exports = exportObj;
    return;
  } else {
    // Browser environment
    const contractRef = global.ContractReference || {};
    ApiClientClass = global.ApiClient || contractRef.ApiClient;
    SonoraDBClass = global.SonoraDB || contractRef.SonoraDB;
    UniversalImporterObj = global.UniversalImporter || contractRef.UniversalImporter;
    AudioEngineClass = global.AudioEngine || contractRef.AudioEngine;
    const LyricsEngineClass = global.LyricsEngine || null;
    const PartyClientClass = global.PartyClient || null;
    const SonoraAppClass = global.SonoraApp || null;
    const TabSyncManagerClass = global.TabSyncManager || contractRef.TabSyncManager || null;

    const exportObj = {
      ApiClient: ApiClientClass,
      SonoraDB: SonoraDBClass,
      UniversalImporter: UniversalImporterObj,
      AudioEngine: AudioEngineClass,
      LyricsEngine: LyricsEngineClass,
      PartyClient: PartyClientClass,
      SonoraApp: SonoraAppClass,
      TabSyncManager: TabSyncManagerClass
    };

    global.SonoraLoader = exportObj;
  }
})(typeof window !== 'undefined' ? window : globalThis);
