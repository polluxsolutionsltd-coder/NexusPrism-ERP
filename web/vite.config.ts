import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// Two pages: the portal (index.html) and the offline field app for technicians (field.html).
// In development, API calls go to the Java core on :8080.
export default defineConfig({
  plugins: [react()],
  build: {
    rolldownOptions: {
      input: { main: 'index.html', field: 'field.html' },
    },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
});
