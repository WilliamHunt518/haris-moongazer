#pragma once

#include "CoreMinimal.h"
#include "GameFramework/GameModeBase.h"
#include "EardstapaGameMode.generated.h"

/** Starts the companion, with a viewer who flies freely (WASD, E and Q, mouse). */
UCLASS()
class AEardstapaGameMode : public AGameModeBase
{
	GENERATED_BODY()

public:
	AEardstapaGameMode();
	virtual void BeginPlay() override;
};
