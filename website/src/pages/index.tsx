import React from 'react';
import Link from '@docusaurus/Link';
import useBaseUrl from '@docusaurus/useBaseUrl';
import useDocusaurusContext from '@docusaurus/useDocusaurusContext';
import Layout from '@theme/Layout';
import Heading from '@theme/Heading';
import greeting from '@site/docs/journeys/img/greeting.webp';
import worker from '@site/docs/journeys/img/worker.webp';
import terminal from '@site/docs/journeys/img/terminal.webp';
import styles from './index.module.css';

const examples = [
  { title: 'Configure a greeting', image: greeting, guide: 'hello' },
  { title: 'Run a hosted worker', image: worker, guide: 'worker' },
  { title: 'Watch terminal tasks', image: terminal, guide: 'terminal-progress' },
];

type FeatureItem = {
  title: string;
  description: string;
};

const features: FeatureItem[] = [
  {
    title: 'Domain Modeling Made Functional',
    description:
      'Zero-allocation opaque types, exhaustive Scala 3 enums, immutable data structures, and smart constructors returning typed errors instead of runtime exceptions.',
  },
  {
    title: 'Kyo Effects & Cross-Platform Reach',
    description:
      'Pure functional cores paired with explicit Kyo effects (Abort, Env, Emit, Clock, Resource, Async) compiled with sbt 2 across JVM, Scala.js, and Scala Native.',
  },
  {
    title: 'User Journeys, Cucumber-Scala & TCKs',
    description:
      'Delivered incrementally through Mermaid user journeys, EARS specs, kyo-test property laws, Cucumber-Scala BDD scenarios, and reusable black-box TCKs.',
  },
];

export default function Home(): React.JSX.Element {
  const { siteConfig } = useDocusaurusContext();
  const badgeSrc = useBaseUrl('/img/moon-lander-scala-badge.png');

  return (
    <Layout title={siteConfig.title} description={siteConfig.tagline}>
      <header className={styles.heroBanner}>
        <div className={`container ${styles.heroContent}`}>
          <img
            src={badgeSrc}
            alt="The Moonrockz bunny piloting a gold lunar lander"
            className={styles.badgeImage}
          />
          <div>
            <Heading as="h1" className="hero__title">
              {siteConfig.title}
            </Heading>
            <p className={styles.heroSubtitle}>{siteConfig.tagline}</p>
            <div className={styles.buttons}>
              <Link className="button button--primary button--lg" to="/docs/intro">
                Get Started
              </Link>
              <Link
                className="button button--secondary button--lg"
                to="/docs/journeys/roadmap"
              >
                Explore User Journeys
              </Link>
            </div>
          </div>
        </div>
      </header>
      <main>
        <section className={`container ${styles.examples}`}>
          <Heading as="h2">Try an example</Heading>
          <div className={styles.gallery}>
            {examples.map(({ title, image, guide }) => (
              <Link key={guide} className={styles.example} to={`/docs/journeys/${guide}`}>
                <img src={image} alt="" />
                <span>{title} <span aria-hidden="true">→</span></span>
              </Link>
            ))}
          </div>
        </section>
        <section className={styles.features}>
          <div className="container">
            <Heading as="h2">Framework features</Heading>
            <div className="row">
              {features.map((item) => (
                <div key={item.title} className="col col--4 margin-bottom--lg">
                  <div className={styles.featureCard}>
                    <Heading as="h3">{item.title}</Heading>
                    <p>{item.description}</p>
                  </div>
                </div>
              ))}
            </div>
          </div>
        </section>
      </main>
    </Layout>
  );
}
