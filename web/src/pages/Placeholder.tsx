// Заглушка экрана: одна страница с названием экрана.
// Реальные экраны появятся в задаче T-09 «Экраны интерфейса по мокапу».

type PlaceholderProps = {
  title: string;
  note: string;
};

export function Placeholder({ title, note }: PlaceholderProps) {
  return (
    <main className="body">
      <section className="card">
        <div className="chead">
          <h2>{title}</h2>
        </div>
        <p className="mut mt">{note}</p>
      </section>
    </main>
  );
}
