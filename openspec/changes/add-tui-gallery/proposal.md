# Try the terminal controls in one application

## Why

A developer choosing a control needs to see how it responds to keys, themes and small windows before building an application around it.

## What Changes

Add a runnable gallery to the existing terminal demo and a companion guide. Use local fixtures only.

```mermaid
journey
  title Try the component library
  section Explore
    JGallery.browse Select a component: 5: Developer
    JGallery.try Interact with the preview: 5: Developer
    JGallery.theme Compare palettes: 5: Developer
    JGallery.output Read the catalogue in CI: 5: Developer
```

## Capabilities

### New Capabilities

- terminal-gallery

## Tracking

Requested directly by the user.

## Impact

JVM tuiDemo, acceptance and documentation only. No new dependency, library API, terminal driver, upstream port or real operation.
