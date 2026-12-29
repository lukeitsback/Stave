import './styles/tokens.css';
import { mount } from 'svelte';
import App from './App.svelte';
import { initI18n } from './lib/i18n/index.svelte';

const target = document.getElementById('app');
if (!target) {
  throw new Error('Root mount element #app not found');
}

void initI18n()
  .catch(() => {})
  .finally(() => {
    mount(App, { target });
  });
