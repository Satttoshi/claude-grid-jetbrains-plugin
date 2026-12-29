import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';
import { viteSingleFile } from 'vite-plugin-singlefile';

// One HTML file with everything in it: the plugin hands it to the IDE's browser as a text, so it cannot load anything.
export default defineConfig({
  plugins: [react(), viteSingleFile()],
  build: {
    target: 'chrome140',
    // The licences of what is in the page; ships next to it.
    license: { fileName: 'licenses.md' },
  },
});
