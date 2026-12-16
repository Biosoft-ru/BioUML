(function() {
    var contextToolbarActions = [];

    /*
     * Init context toolbar
     */
    function initContextToolbar(actions)
    {
        for (i = 0; i < actions.length; i++) 
        {
            var actionProperties = new Action();
            actionProperties.parse(actions[i]);
            contextToolbarActions[i] = actionProperties;
        }
        updateContextToolbar(null, null, [null]);
    }
    
    /*
     * Update context toolbar actions
     */
    //Increments on every update so that stale asynchronous resolutions can be discarded
    var toolbarUpdateId = 0;
    function updateContextToolbar(node, treeObj, paths)
    {
        var nodePaths;
        if (!node || node == null)
        {
            nodePaths = paths != undefined ? paths : [null];
        }
        else
        {
            nodePaths = [getTreeNodePath(node)];
        }
        var updateId = ++toolbarUpdateId;
        //Remove the previous buttons right away: their click handlers are bound
        //to the previous selection and must not stay clickable while the new
        //paths are being resolved (otherwise an action could hit the old element)
        var toolbar = $('#contextToolbar');
        toolbar.children('.fg-buttonset').remove();
        //Resolve the expensive parts (target paths and validity) asynchronously,
        //so a slow server response does not block the UI on every selection change
        resolveActionPaths(nodePaths, function(resolvedPaths)
        {
            if(updateId != toolbarUpdateId)
                return; //A newer update has been requested in the meantime

            var block = $('<div class="fg-buttonset ui-helper-clearfix"></div>');
            for (var i = 0; i < contextToolbarActions.length; i++)
            {
                if (contextToolbarActions[i].id)
                {
                    if(!contextToolbarActions[i].multi && nodePaths.length > 1)
                        continue;
                    var allVisible = resolvedPaths.every(function(rp){
                        if(!rp.path)
                            return contextToolbarActions[i].isVisible(contextToolbarActions[i].useOriginalPath?rp.path:rp.targetPath) === true;
                        //some actions can be applied to invalid elements (like remove or changeType)
                        var actionPath = (contextToolbarActions[i].useOriginalPath || !rp.isValid) ? rp.path : rp.targetPath;
                        if(rp.isValid || contextToolbarActions[i].allowInvalid)
                            return contextToolbarActions[i].isVisible(actionPath) === true;
                        else
                            return false;
                    });
                    if (allVisible)
                    {
                        var action = $('<span class="fg-button ui-state-default fg-button-icon-solo  ui-corner-all" title="' + contextToolbarActions[i].label + '"><img class="fg-button-icon-span" src="' + contextToolbarActions[i].icon + '"></img></span>');
                        (function(actionHandler)
                        {
                            action.click(function(event)
                            {
                                _.each(nodePaths, actionHandler);
                            });
                        })(contextToolbarActions[i].doAction);
                        block.append(action);
                    }
                }
            }
            toolbar.append(block);
        });
    }

    window.initContextToolbar = initContextToolbar;
    window.updateContextToolbar = updateContextToolbar;
    BioUML.selection.addListener(function(completeName) {
        updateContextToolbar(null, null, [completeName]);
    });
})();