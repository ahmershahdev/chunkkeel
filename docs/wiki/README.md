# Wiki publication

The GitHub wiki is a separate Git repository. Its source pages are maintained in this repository and reviewed through pull requests before publication. If the wiki has never been initialized, save an initial Home page at [the project wiki](https://github.com/ahmershahdev/chunkkeel/wiki).

From the repository root with authenticated GitHub CLI, preview the changes and publish the approved source:

```powershell
.\scripts\publish-wiki.ps1
.\scripts\publish-wiki.ps1 -Push
```

The script copies Home, sidebar, roadmap, architecture, algorithms, API, design, security, quality and milestone acceptance pages into a temporary wiki clone. It maps links between wiki pages and rewrites repository-relative images and report links to their correct published URLs. Unrelated wiki pages are preserved. The `-Push` option commits and publishes the prepared pages.
