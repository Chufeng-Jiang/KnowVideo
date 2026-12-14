chrome.sidePanel.setPanelBehavior({ openPanelOnActionClick: true }).catch((error) => {
  console.error('KnowVedio: cannot enable opening the sidebar from the toolbar icon', error)
})
