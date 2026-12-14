# KnowVedio Web

The KnowVedio Vue 3 frontend supports video uploads, Agent analysis, evidence review, and follow-up questions.

```bash
npm ci
npm run dev
```

The development server proxies requests to `http://localhost:9090` through Vite by default. Set `VITE_DEV_PROXY_TARGET` in the project-root `.env` for a different backend address; set `VITE_API_BASE_URL` when deploying the frontend and backend separately.
