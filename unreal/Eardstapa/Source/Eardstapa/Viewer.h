#pragma once

#include "CoreMinimal.h"
#include "GameFramework/SpectatorPawn.h"
#include "Seat.h"
#include "Viewer.generated.h"

class ACockpit;
class APlace;
class AVehicle;

/**
 * Whoever looks at the window, with the mouse and the keys: flying freely, or following a vehicle.
 * Command line: -Follow=UAV-1 to start with following that one, -Distance=15 metres away, and -View=chase, cockpit, nose or down.
 */
UCLASS()
class AViewer : public ASpectatorPawn
{
	GENERATED_BODY()

public:
	AViewer(const FObjectInitializer& Initializer);
	virtual void BeginPlay() override;

	/** Every frame, after the vehicles have moved. */
	void Look(double Seconds, const TMap<FString, TObjectPtr<AVehicle>>& Vehicles, const APlace* Place);

	/** HARIS asks to follow this one, or none. It does, unless whoever is at the window has chosen what to look at. */
	void Stay(const FString& Id);

	/** The line at the bottom of the window, or nothing. */
	FString Help(bool bPanels) const;
	bool IsHelping() const { return bHelp; }
	const FString& Followed() const { return Follow; }

private:
	void Choose(class APlayerController& Player, const TMap<FString, TObjectPtr<AVehicle>>& Vehicles);

	bool bCrewed = false; // somebody sits in the followed vehicle
	FString Follow;
	FString Asked;         // by HARIS
	bool bTaken = false;   // the view, by whoever is at the window
	float Distance = 15;   // metres to the vehicle that is followed
	double Above = 37;     // degrees: how far down one looks at it
	int32 View = 0;        // of the one that is followed: which of Views, or 0 for round about it
	FSeat::FTurn Turn;     // for those
	FSeat Seat;
	UPROPERTY()
	TObjectPtr<ACockpit> Cockpit;
	bool bCursor = false;
	bool bHelp = false;
	bool bHint = true;     // at the start, how to get the help
	double Began = 0;
};
