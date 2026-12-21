# Wiki publication

GitHub requires an initial Home page to be saved in the web interface before its separate Git repository can be cloned. Create the initial page at [the project wiki](https://github.com/ahmershahdev/chunkkeel/wiki). Run from repository root with authenticated GitHub CLI:

```powershell
.\scripts\publish-wiki.ps1
.\scripts\publish-wiki.ps1 -Push
```

The preview command prepares a temporary wiki clone. The second command publishes Home, sidebar and current architecture, algorithms, roadmap, design, quality and security pages from canonical docs. It leaves unrelated pages untouched. Republish when milestones close and at release.
