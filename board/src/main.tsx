import { createRoot } from 'react-dom/client';
import { Board } from './Board';
import { connect } from './connect';
import './style.css';

createRoot(document.getElementById('root')!).render(<Board bridge={connect()} />);
