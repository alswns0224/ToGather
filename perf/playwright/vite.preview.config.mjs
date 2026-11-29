// P1 측정용: 프론트 빌드본(frontend/dist)을 4173에서 띄우고 /api를 백엔드(8080)로 넘긴다.
// frontend/vite.config.ts는 고치지 않는다 (preview에는 프록시가 없어서 이 파일을 따로 쓴다).
import { fileURLToPath } from 'node:url';

export default {
  root: fileURLToPath(new URL('../../frontend', import.meta.url)),
  preview: {
    port: 4173,
    strictPort: true,
    proxy: { '/api': 'http://localhost:8080' },
  },
};
