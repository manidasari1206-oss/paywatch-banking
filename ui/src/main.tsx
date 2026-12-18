import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { App } from './App';
import { AuthProvider } from './auth/AuthContext';
import { applyTheme, initialTheme } from './theme';
import './styles.css';

applyTheme(initialTheme()); // before the first paint, so there is no light flash in dark mode

createRoot(document.getElementById('root')!).render(
  <StrictMode><AuthProvider><App /></AuthProvider></StrictMode>,
);
