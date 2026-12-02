import react from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

// In development, API calls go to the Java core on :8080.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080',
    },
  },
});
