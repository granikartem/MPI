import { navigate } from '../router'

export default function Landing() {
  return (
    <div className="app landing" data-testid="landing-page">
      <h1>ИС «Караваны»</h1>
      <p className="muted">
        Терминал управления караванными перевозками, рисками и организациями.
      </p>
      <div className="landing-actions">
        <button data-testid="landing-open-requests" onClick={() => navigate('/requests')}>Открыть терминал диспетчера</button>
        <button data-testid="landing-open-organizations" onClick={() => navigate('/organizations')}>Открыть консоль организаций</button>
      </div>
    </div>
  )
}
